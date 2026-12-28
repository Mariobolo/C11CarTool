package com.c11.cartool.someip;

import com.c11.cartool.nativepublish.OperationResult;
import com.c11.cartool.nativepublish.OperationState;
import com.c11.cartool.nativepublish.compat.LegacyNativeResultMapper;
import com.c11.cartool.nativepublish.execution.HelperExecutionPlan;
import com.c11.cartool.nativepublish.jobs.JobAccepted;
import com.c11.cartool.nativepublish.jobs.JobEngine;
import com.c11.cartool.nativepublish.jobs.JobException;
import com.c11.cartool.nativepublish.jobs.JobSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * native2 的 HTTP 兼容门面（ADR-007）：调度/状态/TTL/取消/关闭全部由纯 Java {@link JobEngine} 负责；
 * 本类仅保留旧 `Native2Api` 依赖的提交/查询 API、旧 Accepted/Snapshot DTO 与 JSON 形状、错误码翻译，
 * 以及每 job 的旧请求元数据索引（仅用于生成旧 config 摘要字段，不参与生命周期判断）。
 *
 * <p>没有 map 状态机、没有锁内调度、没有随机 token/取消实现；不直接调用 Guard/通道。</p>
 */
public final class Native2JobManager {
    public static final int DEFAULT_MAX_JOBS = JobEngine.DEFAULT_MAX_JOBS;
    public static final long DEFAULT_JOB_TTL_MS = JobEngine.DEFAULT_JOB_TTL_MS;
    public static final String STATE_PENDING = "pending";
    public static final String STATE_RUNNING = "running";
    public static final String STATE_TERMINAL = "terminal";
    /** 仅用于旧兼容字段中表示不确定的内部失败（映射到 JobEngine 的 UNKNOWN/INTERNAL 结果后还原）。 */
    public static final String ST_INTERNAL = "INTERNAL";

    private final JobEngine engine;
    private final Object metadataLock = new Object();
    private final LinkedHashMap<String, LegacyMetadata> metadata = new LinkedHashMap<String, LegacyMetadata>();

    public Native2JobManager(JobEngine engine) {
        if (engine == null) throw new IllegalArgumentException("engine 不能为空");
        this.engine = engine;
    }

    /** 提交已静态校验的请求：登记为 pending 并异步执行；调度/状态/TTL 完全交给 JobEngine。 */
    public Accepted submit(Native2Params.Request request) throws Native2Params.ApiException {
        if (request == null || request.config == null) {
            throw new Native2Params.ApiException(Native2Params.CODE_INTERNAL, "request", ST_INTERNAL,
                    "服务内部错误：请求为空");
        }
        sweepStaleMetadata();
        final HelperExecutionPlan plan;
        try {
            plan = new HelperExecutionPlan(request.config.argv(), request.config.hardTimeoutMs);
        } catch (RuntimeException e) {
            throw internal("实验请求无法生成执行计划");
        }
        final JobAccepted accepted;
        try {
            accepted = engine.submit(plan);
        } catch (JobException e) {
            throw translateSubmitFailure(e);
        }
        synchronized (metadataLock) {
            metadata.put(accepted.jobId, new LegacyMetadata(accepted.jobKey, request));
        }
        return new Accepted(accepted.jobId, accepted.jobKey, accepted.hardTimeoutMs);
    }

    /** 凭据匹配才返回旧兼容快照；未知/缺失/错误/过期统一 1740。 */
    public Snapshot get(String jobId, String jobKey) throws Native2Params.ApiException {
        // 以引擎+已保存的正确凭据清理真正过期/淘汰的元数据；不能因调用方错 key 的 1740 误删仍有效的作业元数据。
        sweepStaleMetadata();
        final JobSnapshot snapshot;
        try {
            snapshot = engine.get(jobId, jobKey);
        } catch (JobException e) {
            if (e.kind == JobException.Kind.NOT_FOUND) {
                throw notFound();
            }
            if (e.kind == JobException.Kind.CLOCK) throw internal("读取时钟失败，无法查询 job");
            throw internal(e.getMessage());
        }
        LegacyMetadata meta;
        synchronized (metadataLock) {
            meta = metadata.get(snapshot.jobId);
        }
        if (meta == null) throw notFound();
        return new Snapshot(snapshot, meta.request);
    }

    /** 幂等关闭：完全委托 JobEngine；终态/运行中收尾结果仍可查询至 TTL 过期。 */
    public void shutdown() {
        engine.shutdown();
    }

    public boolean isShutdown() {
        return engine.isShutdown();
    }

    private Native2Params.ApiException translateSubmitFailure(JobException e) {
        switch (e.kind) {
            case BUSY:
                return new Native2Params.ApiException(Native2Params.CODE_BUSY, "job", Native2Params.STATUS_BUSY,
                        "已有 native=2 实验 job 正在执行；单实例不排队，请等待其进入终态后再提交");
            case CLOSED:
                return internal("native=2 执行器已关闭");
            case CLOCK:
                return internal("读取时钟失败，未登记 job");
            default:
                return new Native2Params.ApiException(Native2Params.CODE_INTERNAL, "service", ST_INTERNAL,
                        e.getMessage() == null ? "native=2 服务内部错误" : e.getMessage());
        }
    }

    /** 清理 JobEngine 中已过期/淘汰的旧请求元数据；以引擎查询为唯一事实，不自行判断 TTL。 */
    private void sweepStaleMetadata() {
        List<Map.Entry<String, LegacyMetadata>> entries;
        synchronized (metadataLock) {
            entries = new ArrayList<Map.Entry<String, LegacyMetadata>>(metadata.entrySet());
        }
        for (Map.Entry<String, LegacyMetadata> entry : entries) {
            try {
                engine.get(entry.getKey(), entry.getValue().jobKey);
            } catch (JobException e) {
                if (e.kind == JobException.Kind.NOT_FOUND) removeMetadata(entry.getKey(), entry.getValue());
            }
        }
    }

    private void removeMetadata(String jobId) {
        if (jobId == null) return;
        synchronized (metadataLock) { metadata.remove(jobId); }
    }

    private void removeMetadata(String jobId, LegacyMetadata expected) {
        synchronized (metadataLock) {
            if (metadata.get(jobId) == expected) metadata.remove(jobId);
        }
    }

    private static Native2Params.ApiException internal(String message) {
        return new Native2Params.ApiException(Native2Params.CODE_INTERNAL, "service", ST_INTERNAL, message);
    }

    private static Native2Params.ApiException notFound() {
        return new Native2Params.ApiException(Native2Params.CODE_JOB_NOT_FOUND, "job",
                Native2Params.STATUS_JOB_NOT_FOUND, "job 不存在、已过期或凭据不匹配");
    }

    private static final class LegacyMetadata {
        final String jobKey;
        final Native2Params.Request request;

        LegacyMetadata(String jobKey, Native2Params.Request request) {
            this.jobKey = jobKey;
            this.request = request;
        }
    }

    /** 提交被接受时返回一次：jobKey 只在此响应中出现，之后任何查询响应均不回显。 */
    public static final class Accepted {
        public final String jobId;
        public final String jobKey;
        public final long hardTimeoutMs;

        Accepted(String jobId, String jobKey, long hardTimeoutMs) {
            this.jobId = jobId;
            this.jobKey = jobKey;
            this.hardTimeoutMs = hardTimeoutMs;
        }

        public String toJson() {
            return "{\"success\":true,\"accepted\":true,\"jobId\":" + Native2Json.quote(jobId)
                    + ",\"jobKey\":" + Native2Json.quote(jobKey)
                    + ",\"status\":\"pending\",\"hardTimeoutMs\":" + hardTimeoutMs + "}";
        }
    }

    /** 并发安全的只读旧兼容快照（从 JobSnapshot+旧请求元数据投影）；不含 jobKey/argv。 */
    public static final class Snapshot {
        public final String jobId;
        public final String state;
        public final boolean terminal;
        public final String status;
        public final boolean ok;
        public final int exitCode;
        public final boolean attempted;
        public final boolean deliveredKnown;
        public final boolean timedOut;
        public final List<String> warnings;
        public final String logTail;
        public final long durationMs;
        public final String reason;
        public final long hardTimeoutMs;
        public final long createdAtMs;
        public final long startedAtMs;
        public final long finishedAtMs;
        public final String app;
        public final int service;
        public final int instance;
        public final List<Integer> groups;
        public final List<String> events;
        public final String reliability;
        public final int count;
        public final int intervalMs;
        public final int timeoutMs;
        public final int stopMs;

        Snapshot(JobSnapshot snapshot, Native2Params.Request request) {
            EnhancedHelperGuard.Config c = request.config;
            OperationResult r = snapshot.result;
            this.jobId = snapshot.jobId;
            this.state = legacyState(snapshot.state);
            this.terminal = snapshot.terminal;
            String legacyStatus = r == null ? null : LegacyNativeResultMapper.toLegacyStatus(r);
            String legacyReason = r == null ? null : r.summary;
            if (r != null && r.state == OperationState.CANCELLED && r.error != null && "SHUTDOWN".equals(r.error.code)) {
                legacyStatus = "INTERRUPTED";
                legacyReason = "服务关闭，实验 job 已取消（未启动 helper）";
            }
            this.status = legacyStatus;
            this.ok = r != null && r.state == OperationState.COMPLETED;
            this.exitCode = r == null ? EnhancedHelperGuard.NO_EXIT_CODE : LegacyNativeResultMapper.toLegacyExitCode(r);
            this.attempted = r != null && r.attempted;
            this.deliveredKnown = false;
            this.timedOut = "TIMEOUT".equals(legacyStatus);
            this.warnings = r == null ? Collections.<String>emptyList() : r.warnings;
            this.logTail = r == null ? "" : r.logTail;
            this.durationMs = r == null ? 0L : r.durationMs;
            this.reason = legacyReason;
            this.hardTimeoutMs = snapshot.hardTimeoutMs;
            this.createdAtMs = snapshot.createdAtMs;
            this.startedAtMs = snapshot.startedAtMs;
            this.finishedAtMs = snapshot.finishedAtMs;
            this.app = c.app;
            this.service = c.service;
            this.instance = c.instance;
            this.groups = c.groups;
            this.reliability = c.reliability;
            this.count = c.count;
            this.intervalMs = c.intervalMs;
            this.timeoutMs = c.timeoutMs;
            this.stopMs = c.stopMs;
            List<String> ev = new ArrayList<String>();
            for (EnhancedHelperGuard.EventSpec e : c.events) ev.add(e.toString());
            this.events = Collections.unmodifiableList(ev);
        }

        private static String legacyState(OperationState state) {
            switch (state) {
                case PENDING: return STATE_PENDING;
                case RUNNING: return STATE_RUNNING;
                default: return STATE_TERMINAL;
            }
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(512);
            sb.append("{\"success\":true,\"found\":true,\"jobId\":").append(Native2Json.quote(jobId));
            sb.append(",\"state\":").append(Native2Json.quote(state));
            sb.append(",\"terminal\":").append(terminal);
            sb.append(",\"status\":").append(status == null ? "null" : Native2Json.quote(status));
            sb.append(",\"ok\":").append(ok);
            sb.append(",\"exitCode\":").append(exitCode);
            sb.append(",\"attempted\":").append(attempted);
            sb.append(",\"deliveredKnown\":false");
            sb.append(",\"timedOut\":").append(timedOut);
            sb.append(",\"warnings\":[");
            for (int i = 0; i < warnings.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(Native2Json.quote(warnings.get(i)));
            }
            sb.append("],\"logTail\":").append(Native2Json.quote(logTail));
            sb.append(",\"durationMs\":").append(durationMs);
            sb.append(",\"reason\":").append(reason == null ? "null" : Native2Json.quote(reason));
            sb.append(",\"hardTimeoutMs\":").append(hardTimeoutMs);
            sb.append(",\"createdAtMs\":").append(createdAtMs);
            sb.append(",\"startedAtMs\":").append(startedAtMs);
            sb.append(",\"finishedAtMs\":").append(finishedAtMs);
            sb.append(",\"config\":{\"app\":").append(Native2Json.quote(app));
            sb.append(",\"service\":").append(service).append(",\"instance\":").append(instance);
            sb.append(",\"groups\":[");
            for (int i = 0; i < groups.size(); i++) { if (i > 0) sb.append(','); sb.append(groups.get(i).intValue()); }
            sb.append("],\"events\":[");
            for (int i = 0; i < events.size(); i++) { if (i > 0) sb.append(','); sb.append(Native2Json.quote(events.get(i))); }
            sb.append("],\"reliability\":").append(Native2Json.quote(reliability));
            sb.append(",\"count\":").append(count).append(",\"intervalMs\":").append(intervalMs);
            sb.append(",\"timeoutMs\":").append(timeoutMs).append(",\"stopMs\":").append(stopMs);
            sb.append("}}");
            return sb.toString();
        }
    }
}
