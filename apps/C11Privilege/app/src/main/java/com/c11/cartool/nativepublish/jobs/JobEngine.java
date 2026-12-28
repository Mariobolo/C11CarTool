package com.c11.cartool.nativepublish.jobs;

import com.c11.cartool.nativepublish.ErrorCategory;
import com.c11.cartool.nativepublish.EvidenceLevel;
import com.c11.cartool.nativepublish.OperationError;
import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.execution.HelperExecutionBackend;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * 纯 Java 有界作业引擎（ADR-006）：单活动槽位、不可变快照、凭据授权查询、TTL/容量淘汰、取消/关闭、
 * 后端异常收尾。执行后端/执行器/时钟/身份生成全部注入，不依赖 Android/HTTP/c11d/旧 Guard。
 *
 * <p>取消语义：PENDING 立即取消；RUNNING 仅协作式中断并标记 cancelRequested，不伪造终态，
 * 最终状态以后端实际返回为准。引擎不自行重试、不自行提升证据等级、不暴露 jobKey。</p>
 */
public final class JobEngine {
    public static final int DEFAULT_MAX_JOBS = 64;
    public static final long DEFAULT_JOB_TTL_MS = 600000L;
    public static final int MAX_IDENTITY_ATTEMPTS = 8;

    private final Object lock = new Object();
    private final LinkedHashMap<String, Job> jobs = new LinkedHashMap<String, Job>();
    private final HelperExecutionBackend backend;
    private final ExecutorService executor;
    private final JobClock clock;
    private final JobIdentityGenerator identities;
    private final int maxJobs;
    private final long ttlMs;
    private final JobLifecycleListener listener;
    private String activeJobId;
    private boolean shutdown;

    public JobEngine(HelperExecutionBackend backend, ExecutorService executor, JobClock clock,
                     JobIdentityGenerator identities) {
        this(backend, executor, clock, identities, DEFAULT_MAX_JOBS, DEFAULT_JOB_TTL_MS);
    }

    public JobEngine(HelperExecutionBackend backend, ExecutorService executor, JobClock clock,
                     JobIdentityGenerator identities, int maxJobs, long ttlMs) {
        this(backend, executor, clock, identities, maxJobs, ttlMs, null);
    }

    /**
     * 可选生命周期监听器（运行时审计接线）：为 null 时无操作；任何回调异常被隔离，不影响作业状态/结果。
     */
    public JobEngine(HelperExecutionBackend backend, ExecutorService executor, JobClock clock,
                     JobIdentityGenerator identities, int maxJobs, long ttlMs,
                     JobLifecycleListener listener) {
        if (backend == null) throw new IllegalArgumentException("backend 不能为空");
        if (executor == null) throw new IllegalArgumentException("executor 不能为空");
        if (clock == null) throw new IllegalArgumentException("clock 不能为空");
        if (identities == null) throw new IllegalArgumentException("identities 不能为空");
        if (maxJobs < 1) throw new IllegalArgumentException("maxJobs 必须 >= 1");
        if (ttlMs < 1L) throw new IllegalArgumentException("ttlMs 必须 >= 1");
        this.backend = backend;
        this.executor = executor;
        this.clock = clock;
        this.identities = identities;
        this.maxJobs = maxJobs;
        this.ttlMs = ttlMs;
        this.listener = listener;
    }

    /** 提交一个不可变执行计划；成功登记后异步执行，绝不在调用线程调用后端。 */
    public JobAccepted submit(final HelperExecutionPlan plan) throws JobException {
        if (plan == null) throw new IllegalArgumentException("plan 不能为空");
        try {
            return submitInternal(plan);
        } catch (JobException e) {
            emitRejected("JOB_REJECTED_" + e.kind.name());
            throw e;
        }
    }

    private JobAccepted submitInternal(final HelperExecutionPlan plan) throws JobException {
        final Job job;
        final long now;
        synchronized (lock) {
            if (shutdown) throw new JobException(JobException.Kind.CLOSED, "作业引擎已关闭，拒绝新提交");
            now = nowOrThrow("读取时钟失败，未登记作业");
            purgeExpiredLocked(now);
            if (activeJobId != null) {
                throw new JobException(JobException.Kind.BUSY, "已有作业正在执行；单实例不排队，请等待其进入终态后再提交");
            }
            if (jobs.size() >= maxJobs && !evictOldestTerminalLocked()) {
                throw new JobException(JobException.Kind.CAPACITY, "作业存储已满且无可淘汰的终态记录");
            }
            JobIdentity identity = generateUniqueIdentityLocked();
            job = new Job(identity.jobId, identity.jobKey, plan, now);
            jobs.put(job.jobId, job);
            activeJobId = job.jobId;
        }
        try {
            executor.execute(new Runnable() {
                @Override public void run() { executeJob(job.jobId); }
            });
        } catch (Throwable t) {
            boolean closedNow;
            synchronized (lock) {
                if (jobs.get(job.jobId) == job) jobs.remove(job.jobId);
                if (job.jobId.equals(activeJobId)) activeJobId = null;
                closedNow = shutdown;
            }
            if (closedNow) {
                throw new JobException(JobException.Kind.CLOSED, "作业引擎已关闭，提交未调度/已回滚");
            }
            throw new JobException(JobException.Kind.INTERNAL, "执行器拒绝调度作业；未启动 helper，已回滚占位");
        }
        emitAccepted(job.jobId);
        return new JobAccepted(job.jobId, job.jobKey, plan.hardTimeoutMs(), now);
    }

    /** 凭据匹配才返回快照；未知/缺失/不匹配/过期统一 NOT_FOUND，不泄露存在性。 */
    public JobSnapshot get(String jobId, String jobKey) throws JobException {
        synchronized (lock) {
            long now = nowOrThrow("读取时钟失败，无法查询作业");
            purgeExpiredLocked(now);
            Job job = lookupLocked(jobId, jobKey);
            return job.snapshot();
        }
    }

    /**
     * 请求取消：PENDING 立即 CANCELLED；RUNNING 仅标记 cancelRequested 并在锁内中断 worker，
     * 由后端返回的真实结果收尾；终态幂等返回当前快照。凭证规则同 get。
     */
    public JobSnapshot cancel(String jobId, String jobKey) throws JobException {
        JobSnapshot snapshot;
        OperationResult finished = null;
        String finishedJobId = null;
        synchronized (lock) {
            long now = nowOrThrow("读取时钟失败，无法取消作业");
            purgeExpiredLocked(now);
            Job job = lookupLocked(jobId, jobKey);
            if (job.state == OperationState.PENDING) {
                job.cancelRequested = true;
                job.result = syntheticCancel("CANCELLED", "作业在启动前被取消", "作业在启动前已取消；未启动 helper；deliveredKnown=false", 0L);
                job.state = job.result.state;
                job.finishedAtMs = safeNow();
                if (job.jobId.equals(activeJobId)) activeJobId = null;
                job.workerThread = null;
                finishedJobId = job.jobId;
                finished = job.result;
            } else if (job.state == OperationState.RUNNING) {
                job.cancelRequested = true;
                if (job.workerThread != null) job.workerThread.interrupt();
            }
            snapshot = job.snapshot();
        }
        if (finished != null) emitFinished(finishedJobId, finished);
        return snapshot;
    }

    /** 幂等关闭：拒绝新提交，全部 PENDING 取消；运行中交协作中断并最终由后端结果收尾。 */
    public void shutdown() {
        List<Job> completedNow = new ArrayList<Job>();
        synchronized (lock) {
            if (shutdown) return;
            shutdown = true;
            for (Job job : jobs.values()) {
                if (job.state == OperationState.PENDING) {
                    job.result = syntheticCancel("SHUTDOWN", "服务关闭，作业在启动前被取消", "服务关闭，job 尚未启动；deliveredKnown=false", 0L);
                    job.state = job.result.state;
                    job.finishedAtMs = safeNow();
                    if (job.jobId.equals(activeJobId)) activeJobId = null;
                    completedNow.add(job);
                }
            }
        }
        for (Job job : completedNow) emitFinished(job.jobId, job.result);
        try { executor.shutdownNow(); } catch (Throwable ignored) { }
    }

    public boolean isShutdown() {
        synchronized (lock) { return shutdown; }
    }

    private void executeJob(String jobId) {
        final Job job;
        final long startedAt;
        synchronized (lock) {
            job = jobs.get(jobId);
            if (job == null || job.state != OperationState.PENDING) return;
            job.state = OperationState.RUNNING;
            startedAt = safeNow();
            job.startedAtMs = startedAt;
            job.workerThread = Thread.currentThread();
        }
        OperationResult result = null;
        try {
            result = backend.execute(job.plan);
            if (result == null) {
                result = backendFailure(startedAt, "BACKEND_PROTOCOL", "backend 返回空结果，结果不确定；请检查残留");
            } else if (!result.state.isTerminal()) {
                result = backendFailure(startedAt, "BACKEND_PROTOCOL", "backend 返回非终态结果(" + result.state + ")，结果不确定；请检查残留");
            }
        } catch (Throwable t) {
            result = backendFailure(startedAt, "BACKEND_EXCEPTION", "backend 执行异常，结果不确定；请检查残留: " + t.getClass().getSimpleName());
        } finally {
            long finishedAt = safeNow();
            OperationResult finished = null;
            synchronized (lock) {
                if (job.state == OperationState.RUNNING && job.jobId.equals(activeJobId)) {
                    job.result = result != null ? result
                            : backendFailure(startedAt, "BACKEND_EXCEPTION", "backend 未返回结果，结果不确定；请检查残留");
                    job.state = job.result.state;
                    job.finishedAtMs = finishedAt;
                    job.workerThread = null;
                    activeJobId = null;
                    finished = job.result;
                }
            }
            if (finished != null) emitFinished(job.jobId, finished);
        }
    }

    private String providerId() {
        try {
            com.c11.cartool.nativepublish.ProviderCapabilities caps = backend.capabilities();
            return caps == null ? null : caps.providerId;
        } catch (Throwable t) {
            return null;
        }
    }

    private void emitAccepted(String jobId) {
        if (listener == null) return;
        try { listener.onAccepted(jobId, providerId()); } catch (Throwable ignored) { }
    }

    private void emitRejected(String code) {
        if (listener == null) return;
        try { listener.onRejected(providerId(), code); } catch (Throwable ignored) { }
    }

    private void emitFinished(String jobId, OperationResult result) {
        if (listener == null || result == null) return;
        try { listener.onFinished(jobId, providerId(), result); } catch (Throwable ignored) { }
    }

    private OperationResult backendFailure(long startedAt, String code, String message) {
        OperationError error = new OperationError(code, ErrorCategory.INTERNAL, message, false);
        String warning = "backend 结果不确定；deliveredKnown=false；请检查残留并按冷却策略处理";
        return OperationResult.terminal(OperationState.UNKNOWN, false, null, EvidenceLevel.NONE, error,
                Collections.singletonList(warning), elapsed(startedAt), message, "");
    }

    private static OperationResult syntheticCancel(String code, String summary, String warning, long durationMs) {
        OperationError error = new OperationError(code, ErrorCategory.INTERRUPTED, summary, false);
        return OperationResult.terminal(OperationState.CANCELLED, false, null, EvidenceLevel.NONE, error,
                Collections.singletonList(warning), durationMs, summary, "");
    }

    private Job lookupLocked(String jobId, String jobKey) throws JobException {
        Job job = jobId == null ? null : jobs.get(jobId);
        if (job == null || !sameSecret(job.jobKey, jobKey)) {
            throw new JobException(JobException.Kind.NOT_FOUND, "作业不存在、已过期或凭据不匹配");
        }
        return job;
    }

    private JobIdentity generateUniqueIdentityLocked() throws JobException {
        for (int i = 0; i < MAX_IDENTITY_ATTEMPTS; i++) {
            JobIdentity identity;
            try {
                identity = identities.next();
            } catch (Throwable t) {
                throw new JobException(JobException.Kind.INTERNAL, "生成作业标识失败，未登记作业");
            }
            if (identity == null || identity.jobId == null || identity.jobId.isEmpty()
                    || identity.jobKey == null || identity.jobKey.isEmpty()) {
                continue;
            }
            if (!jobs.containsKey(identity.jobId)) return identity;
        }
        throw new JobException(JobException.Kind.INTERNAL, "无法生成唯一作业标识，未登记作业");
    }

    private void purgeExpiredLocked(long now) {
        Iterator<Map.Entry<String, Job>> it = jobs.entrySet().iterator();
        while (it.hasNext()) {
            Job job = it.next().getValue();
            if (job.state.isTerminal() && job.finishedAtMs > 0L && now >= job.finishedAtMs
                    && now - job.finishedAtMs >= ttlMs) {
                it.remove();
            }
        }
    }

    private boolean evictOldestTerminalLocked() {
        String oldestId = null;
        long oldestAt = Long.MAX_VALUE;
        for (Job job : jobs.values()) {
            if (job.state.isTerminal() && job.finishedAtMs < oldestAt) {
                oldestAt = job.finishedAtMs;
                oldestId = job.jobId;
            }
        }
        if (oldestId == null) return false;
        jobs.remove(oldestId);
        return true;
    }

    private long nowOrThrow(String message) throws JobException {
        try {
            return clock.nowMs();
        } catch (Throwable t) {
            throw new JobException(JobException.Kind.CLOCK, message);
        }
    }

    private long safeNow() {
        try {
            return clock.nowMs();
        } catch (Throwable t) {
            return System.currentTimeMillis();
        }
    }

    private long elapsed(long startedAt) {
        long delta = safeNow() - startedAt;
        return delta < 0L ? 0L : delta;
    }

    private static boolean sameSecret(String expected, String supplied) {
        if (expected == null || supplied == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static final class Job {
        final String jobId;
        final String jobKey;
        final HelperExecutionPlan plan;
        final long createdAtMs;
        OperationState state = OperationState.PENDING;
        long startedAtMs;
        long finishedAtMs;
        OperationResult result;
        boolean cancelRequested;
        Thread workerThread;

        Job(String jobId, String jobKey, HelperExecutionPlan plan, long createdAtMs) {
            this.jobId = jobId;
            this.jobKey = jobKey;
            this.plan = plan;
            this.createdAtMs = createdAtMs;
        }

        JobSnapshot snapshot() {
            return new JobSnapshot(jobId, state, result, createdAtMs, startedAtMs, finishedAtMs,
                    plan.hardTimeoutMs(), cancelRequested);
        }
    }
}
