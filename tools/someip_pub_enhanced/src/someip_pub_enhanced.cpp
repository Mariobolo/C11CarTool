// someip_pub_enhanced.cpp
//
// Offline-built prototype of a "generic bus base enhanced helper" that speaks
// directly to the original vendor C++ API exported by libsomeip.leapmotor.so
// (arm64-v8a), without JNI, without embedding a JVM, and without patching the
// vendor library. It replaces the experimental assets/pubinit helper and fixes
// its main gaps:
//   * reliability is mapped exactly like the vendor JNI layer
//       CLI udp -> internal 2 (UNRELIABLE), tcp -> 1 (RELIABLE), both -> 3
//   * per-event protocol via exported add_event_by_protocol()
//   * all groups/events are added BEFORE start()
//   * waits for the library's own `registered` flag (this+0xBA) before notify
//   * never relies on "notify returned"; reports registration state around
//     every notify and returns explicit non-zero exit codes on failure
//   * multi-event, multi-group, multi-cycle, 100 ms pulses with absolute
//     CLOCK_MONOTONIC deadlines, and a graceful stop() at the end
//
// Target: aarch64-linux-android28, libc++ (static by default), PIE.
// See README.md / FEASIBILITY.md. This tool has NOT been run on a device or
// under emulation in this offline session; see FEASIBILITY.md for the exact
// verification that was and was not possible.

#include "someip_abi.hpp"

#include <cerrno>
#include <cinttypes>
#include <csignal>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <new>
#include <string>
#include <vector>

#include <sys/types.h>
#include <time.h>
#include <unistd.h>

namespace {

constexpr const char* kVersion = "1.0.0";
constexpr uint64_t kExpectedLibSize = 68944ULL;
constexpr uint64_t kExpectedLibFnv1a64 = 0xFB6FF44A3DD473F1ULL;
constexpr size_t kMaxPayload = 65535;
constexpr size_t kMaxEvents = 64;
constexpr size_t kMaxGroups = 64;
constexpr size_t kUdpMtuWarn = 1400;

// Exit codes (documented in README.md).
enum ExitCode : int {
    EXIT_OK = 0,
    EXIT_USAGE = 2,         // bad command line
    EXIT_LIB = 3,           // library missing in /proc/self/maps, fingerprint mismatch, ABI self-check failed
    EXIT_INIT = 4,          // libsomeip_pub::init() returned false (application->init failed)
    EXIT_REG_TIMEOUT = 5,   // registered flag never became 1 within --timeout-ms
    EXIT_LOST_REG = 6,      // registration missing before/after a scheduled notify; remaining sends skipped
    EXIT_INTERRUPTED = 7,   // SIGINT/SIGTERM/SIGHUP
    EXIT_INTERNAL = 8,      // internal inconsistency (e.g. stop() left started=1)
};

// ---------------------------------------------------------------------------
// logging
// ---------------------------------------------------------------------------

int64_t g_t0_ns = 0;
volatile sig_atomic_t g_stop = 0;

int64_t mono_ns() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

double ms_since_start() {
    return static_cast<double>(mono_ns() - g_t0_ns) / 1e6;
}

void vlog_to(FILE* f, const char* level, const char* fmt, va_list ap) {
    std::fprintf(f, "[%10.3f ms] %s", ms_since_start(), level);
    std::vfprintf(f, fmt, ap);
    std::fputc('\n', f);
    std::fflush(f);
}

void log_info(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vlog_to(stdout, "info: ", fmt, ap);
    va_end(ap);
}

void log_warn(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vlog_to(stdout, "warn: ", fmt, ap);
    va_end(ap);
}

// Errors go to stdout (so a redirected log is self-contained) AND stderr.
void log_err(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vlog_to(stdout, "ERROR: ", fmt, ap);
    va_end(ap);
    va_start(ap, fmt);
    vlog_to(stderr, "ERROR: ", fmt, ap);
    va_end(ap);
}

// ---------------------------------------------------------------------------
// small utilities
// ---------------------------------------------------------------------------

std::string lower_ascii(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}

bool starts_with(const std::string& s, const char* prefix) {
    const size_t n = std::strlen(prefix);
    return s.size() >= n && s.compare(0, n, prefix) == 0;
}

bool parse_uint(const std::string& s, uint64_t minv, uint64_t maxv, uint64_t& out) {
    if (s.empty() || s.size() > 24) return false;
    int base = 10;
    size_t start = 0;
    if (s.size() > 2 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) {
        base = 16;
        start = 2;
    }
    if (start >= s.size()) return false;
    for (size_t i = start; i < s.size(); ++i) {
        const char c = s[i];
        const bool digit = (c >= '0' && c <= '9');
        const bool hex = base == 16 && ((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'));
        if (!digit && !hex) return false;
    }
    errno = 0;
    char* end = nullptr;
    const unsigned long long v = std::strtoull(s.c_str(), &end, base);
    if (errno != 0 || end == s.c_str() || *end != '\0') return false;
    if (v < minv || v > maxv) return false;
    out = static_cast<uint64_t>(v);
    return true;
}

bool parse_hex_bytes(const std::string& in, std::vector<uint8_t>& out, std::string& err) {
    std::vector<uint8_t> bytes;
    int hi = -1;
    for (const char c : in) {
        if (c == ' ' || c == '\t' || c == ':' || c == '-' || c == '_') continue;
        int v;
        if (c >= '0' && c <= '9') v = c - '0';
        else if (c >= 'a' && c <= 'f') v = c - 'a' + 10;
        else if (c >= 'A' && c <= 'F') v = c - 'A' + 10;
        else {
            err = std::string("invalid hex character '") + c + "'";
            return false;
        }
        if (hi < 0) hi = v;
        else {
            bytes.push_back(static_cast<uint8_t>((hi << 4) | v));
            hi = -1;
        }
    }
    if (hi >= 0) {
        err = "odd number of hex digits";
        return false;
    }
    out.swap(bytes);
    return true;
}

// Payload spec used by --event ...=<spec>, --pulse-high and --pulse-low:
//   "hex:AABBCC"  -> raw bytes
//   "text:abc"    -> literal ASCII/UTF-8 bytes "abc"
//   anything else -> literal ASCII/UTF-8 bytes (e.g. "1", "0", "hello")
bool parse_payload_spec(const std::string& spec, std::vector<uint8_t>& out, std::string& err) {
    if (starts_with(lower_ascii(spec.substr(0, 4)), "hex:")) {
        return parse_hex_bytes(spec.substr(4), out, err);
    }
    if (starts_with(lower_ascii(spec.substr(0, 5)), "text:")) {
        const std::string lit = spec.substr(5);
        out.assign(lit.begin(), lit.end());
        return true;
    }
    out.assign(spec.begin(), spec.end());
    return true;
}

bool read_file_bytes(const std::string& path, size_t max_bytes, std::vector<uint8_t>& out, std::string& err) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) {
        err = "cannot open '" + path + "': " + std::strerror(errno);
        return false;
    }
    std::vector<uint8_t> data;
    uint8_t buf[8192];
    for (;;) {
        const size_t n = std::fread(buf, 1, sizeof buf, f);
        if (n > 0) {
            if (data.size() + n > max_bytes) {
                std::fclose(f);
                err = "file '" + path + "' is larger than the maximum payload size";
                return false;
            }
            data.insert(data.end(), buf, buf + n);
        }
        if (n < sizeof buf) {
            if (std::ferror(f)) {
                err = "read error on '" + path + "'";
                std::fclose(f);
                return false;
            }
            break;
        }
    }
    std::fclose(f);
    out.swap(data);
    return true;
}

// ---------------------------------------------------------------------------
// CLI types
// ---------------------------------------------------------------------------

enum class Proto { Udp, Tcp, Both };

const char* proto_name(Proto p) {
    switch (p) {
        case Proto::Udp: return "udp";
        case Proto::Tcp: return "tcp";
        case Proto::Both: return "both";
    }
    return "?";
}

// Java/CLI value 1/2/3 -> the vendor's internal reliability_type_e.
// Mirrors JNI VSomeipPubNative_init @0x52a8..0x52c0 and
// addEventByProtocol @0x56a4..0x56cc: 1->2, 2->1, other->3.
vsomeip_v3::reliability_type_e internal_reliability(Proto p) {
    switch (p) {
        case Proto::Udp: return vsomeip_v3::UNRELIABLE;              // 2
        case Proto::Tcp: return vsomeip_v3::RELIABLE;                // 1
        case Proto::Both: return vsomeip_v3::RELIABLE_AND_UNRELIABLE; // 3
    }
    return vsomeip_v3::RELIABLE_AND_UNRELIABLE;
}

bool parse_proto(const std::string& s, Proto& out) {
    const std::string l = lower_ascii(s);
    if (l == "udp" || l == "1") { out = Proto::Udp; return true; }
    if (l == "tcp" || l == "2") { out = Proto::Tcp; return true; }
    if (l == "both" || l == "udp_or_tcp" || l == "3") { out = Proto::Both; return true; }
    return false;
}

struct EventSpec {
    uint16_t id = 0;
    bool proto_override = false;  // explicit :udp/:tcp/:both on this event
    Proto proto = Proto::Udp;     // valid when proto_override
    std::vector<uint8_t> payload;
};

struct Config {
    std::string app;
    uint16_t service = 0;
    uint16_t instance = 0;
    std::vector<uint16_t> groups;
    std::vector<EventSpec> events;
    Proto reliability = Proto::Udp;
    bool pulse_mode = false;
    std::vector<uint8_t> pulse_high;
    std::vector<uint8_t> pulse_low;
    uint64_t count = 1;
    uint64_t interval_ms = 100;
    uint64_t pulse_gap_ms = 100;
    uint64_t timeout_ms = 8000;
    uint64_t stop_ms = 300;
    bool allow_unverified_lib = false;
    bool check_lib = false;
    bool show_help = false;
    bool show_version = false;
};

// Raw strings collected from argv before validation.
struct RawOpts {
    bool help = false, version = false, check_lib = false, allow_unverified = false;
    bool has_app = false, has_service = false, has_instance = false, has_reliability = false;
    bool has_value = false, has_hex = false, has_file = false;
    bool has_count = false, has_interval = false, has_gap = false, has_timeout = false, has_stop = false;
    bool has_pulse_high = false, has_pulse_low = false;
    std::string app, service, instance, reliability;
    std::string value, hex, file;
    std::string count, interval, gap, timeout, stop;
    std::string pulse_high, pulse_low;
    std::vector<std::string> groups;
    std::vector<std::string> events;
};

void print_version() {
    std::printf("someip_pub_enhanced %s (arm64-v8a, ABI for libsomeip.leapmotor.so size=%" PRIu64 " fnv1a64=0x%016" PRIX64 ")\n",
                kVersion, kExpectedLibSize, kExpectedLibFnv1a64);
}

void print_usage() {
    print_version();
    std::printf(
        "\n"
        "Usage:\n"
        "  someip_pub_enhanced --app NAME --service N --instance N --group G --event SPEC [more --group]\n"
        "                      [more --event SPEC] [--value TEXT | --hex HEX | --file PATH]\n"
        "                      [--reliability udp|tcp|both] [--count N] [--interval-ms M]\n"
        "                      [--pulse-high SPEC] [--pulse-low SPEC] [--pulse-gap-ms G]\n"
        "                      [--timeout-ms T] [--stop-ms S] [--allow-unverified-lib]\n"
        "  someip_pub_enhanced --check-lib [--allow-unverified-lib]\n"
        "  someip_pub_enhanced --help | --version\n"
        "\n"
        "Required for publishing:\n"
        "  --app NAME          vsomeip application name (must exist in /vendor/etc/vsomeip/someip.json).\n"
        "                      Allowed chars: [A-Za-z0-9_.-], 1..127 chars. No shell quoting needed.\n"
        "  --service N         16-bit service id (1..65535; decimal or 0x hex).\n"
        "  --instance N        16-bit instance id (0..65535; decimal or 0x hex).\n"
        "  --group G           Eventgroup id (0..65535). Repeatable; at least one required.\n"
        "  --event SPEC        Repeatable; at least one required. SPEC forms:\n"
        "                        <id>                       uses --reliability and the default payload\n"
        "                        <id>:<udp|tcp|both>        per-event protocol via add_event_by_protocol()\n"
        "                        <id>=<payload>              inline payload for this event\n"
        "                        <id>:<proto>=<payload>      both\n"
        "                      <id> is decimal or 0x hex. <payload> is 'hex:AABB', 'text:abc', or literal.\n"
        "                      Do not repeat the same event id.\n"
        "  Default payload for events without an inline one: one of --value, --hex, --file.\n"
        "  --value TEXT        Literal bytes (UTF-8/ASCII) of TEXT, no NUL terminator is appended.\n"
        "  --hex HEX           Raw bytes from hex digits (spaces/':'/'-' separators allowed, even count).\n"
        "  --file PATH         Raw bytes read from a local file (1..65535 bytes).\n"
        "\n"
        "Protocol / reliability:\n"
        "  --reliability P     Default protocol for events without :proto. udp (default) | tcp | both.\n"
        "                      Mapped to vendor internal values: udp->2, tcp->1, both->3 (same as JNI).\n"
        "  Per-event :proto uses add_event_by_protocol(event, internal). Events without it use\n"
        "  add_event(event) after init() stored the global mapped reliability.\n"
        "\n"
        "Sending:\n"
        "  --count N           Number of cycles/sends (default 1).\n"
        "  --interval-ms M     Normal mode: period between cycle starts (default 100).\n"
        "                      Pulse mode: period between high-phase starts (default = --pulse-gap-ms).\n"
        "  --pulse-high SPEC   Pulse mode high payload (hex:AABB / text:abc / literal; default '1' is NOT\n"
        "                      implied: both --pulse-high and --pulse-low are required).\n"
        "  --pulse-low SPEC    Pulse mode low payload (same SPEC syntax).\n"
        "  --pulse-gap-ms G    Pulse mode: time from high start to low start (default 100; must be >=1\n"
        "                      and <= interval-ms). Example 100 ms strict pulse: --pulse-high 1\n"
        "                      --pulse-low 0 --pulse-gap-ms 100 --interval-ms 100\n"
        "                      Every cycle: send high at T, low at T+gap, next high at T+interval.\n"
        "                      In pulse mode each phase sends ALL events with that phase's payload;\n"
        "                      inline payloads and --value/--hex/--file are rejected with pulse options.\n"
        "  --timeout-ms T      Max wait for the library's registered flag after start() (default 8000).\n"
        "                      Also used to re-wait if registration is lost before a scheduled notify.\n"
        "  --stop-ms S         Grace wait after the final notify before calling lib stop() (default 300).\n"
        "\n"
        "Safety / diagnostics:\n"
        "  --check-lib         Do not publish. Verify the loaded library path/size/fingerprint and the\n"
        "                      caller-constructed object layout, then exit 0 (or 3).\n"
        "  --allow-unverified-lib  Continue even if the loaded libsomeip fingerprint differs from the\n"
        "                      build this ABI was derived from (NOT recommended; see FEASIBILITY.md).\n"
        "  --help, --version\n"
        "\n"
        "Exit codes:\n"
        "  0 ok (every notify was issued while registered was observed 1 before AND after the call;\n"
        "    delivery itself is NOT acknowledged by the vendor API)\n"
        "  2 usage error    3 library fingerprint/ABI check failed or library not loaded\n"
        "  4 init() returned false    5 registered timeout    6 registration lost during sending\n"
        "  7 interrupted by signal    8 internal check failed after stop()\n"
        "\n"
        "Examples:\n"
        "  someip_pub_enhanced --check-lib\n"
        "  someip_pub_enhanced --app car_main_pub --service 32785 --instance 32786 --group 32768 \\\n"
        "      --event 1004 --value 1 --reliability udp --count 1\n"
        "  someip_pub_enhanced --app c11_can_pub --service 36931 --instance 36932 --group 17424 \\\n"
        "      --event 11166:udp=hex:0000000000000000 --event 1110:tcp=hex:01000000 --count 3 --interval-ms 200\n"
        "  someip_pub_enhanced --app car_main_pub --service 32785 --instance 32786 --group 32768 \\\n"
        "      --event 1004 --pulse-high 1 --pulse-low 0 --pulse-gap-ms 100 --interval-ms 100 --count 10\n"
        "\n"
        "Notes:\n"
        "  * init() blocks forever while the vendor property lp_someip_route_state != 1 (vendor behaviour).\n"
        "    Wrap the helper with a shell `timeout` (toybox) if you need a hard upper bound.\n"
        "  * The helper does not deliver an acknowledgement: vsomeip notify is fire-and-forget. Exit 0\n"
        "    means the vendor library accepted calls while its registered flag was set, nothing more.\n"
        "  * Without LD_LIBRARY_PATH/loader setup the dynamic linker aborts before main() when the\n"
        "    NEEDED libsomeip.leapmotor.so cannot be found; see README.md deployment section.\n");
}

// ---------------------------------------------------------------------------
// Raw option parsing
// ---------------------------------------------------------------------------

bool take_value(const std::string& opt, bool has_eq, const std::string& eq_val, int& i, int argc, char** argv,
                std::string& out, std::string& err) {
    if (has_eq) {
        out = eq_val;
        return true;
    }
    if (i + 1 >= argc) {
        err = "option " + opt + " requires a value";
        return false;
    }
    out = argv[++i];
    return true;
}

bool parse_raw(int argc, char** argv, RawOpts& raw, std::string& err) {
    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        std::string eq_val;
        bool has_eq = false;
        if (starts_with(a, "--")) {
            const size_t eq = a.find('=');
            if (eq != std::string::npos) {
                eq_val = a.substr(eq + 1);
                a = a.substr(0, eq);
                has_eq = true;
            }
        }
        auto value = [&](std::string& dst) -> bool {
            return take_value(a, has_eq, eq_val, i, argc, argv, dst, err);
        };
        auto flag = [&](bool& dst) -> bool {
            if (has_eq) {
                err = "option " + a + " does not take a value";
                return false;
            }
            dst = true;
            return true;
        };

        if (a == "--help" || a == "-h") {
            if (!flag(raw.help)) return false;
        } else if (a == "--version") {
            if (!flag(raw.version)) return false;
        } else if (a == "--check-lib") {
            if (!flag(raw.check_lib)) return false;
        } else if (a == "--allow-unverified-lib") {
            if (!flag(raw.allow_unverified)) return false;
        } else if (a == "--app") {
            if (!value(raw.app)) return false;
            raw.has_app = true;
        } else if (a == "--service") {
            if (!value(raw.service)) return false;
            raw.has_service = true;
        } else if (a == "--instance") {
            if (!value(raw.instance)) return false;
            raw.has_instance = true;
        } else if (a == "--group") {
            std::string v;
            if (!value(v)) return false;
            raw.groups.push_back(v);
        } else if (a == "--event") {
            std::string v;
            if (!value(v)) return false;
            raw.events.push_back(v);
        } else if (a == "--value") {
            if (!value(raw.value)) return false;
            raw.has_value = true;
        } else if (a == "--hex") {
            if (!value(raw.hex)) return false;
            raw.has_hex = true;
        } else if (a == "--file") {
            if (!value(raw.file)) return false;
            raw.has_file = true;
        } else if (a == "--reliability") {
            if (!value(raw.reliability)) return false;
            raw.has_reliability = true;
        } else if (a == "--count") {
            if (!value(raw.count)) return false;
            raw.has_count = true;
        } else if (a == "--interval-ms") {
            if (!value(raw.interval)) return false;
            raw.has_interval = true;
        } else if (a == "--pulse-high") {
            if (!value(raw.pulse_high)) return false;
            raw.has_pulse_high = true;
        } else if (a == "--pulse-low") {
            if (!value(raw.pulse_low)) return false;
            raw.has_pulse_low = true;
        } else if (a == "--pulse-gap-ms") {
            if (!value(raw.gap)) return false;
            raw.has_gap = true;
        } else if (a == "--timeout-ms") {
            if (!value(raw.timeout)) return false;
            raw.has_timeout = true;
        } else if (a == "--stop-ms") {
            if (!value(raw.stop)) return false;
            raw.has_stop = true;
        } else {
            err = "unknown argument '" + std::string(argv[i]) + "'";
            return false;
        }
    }
    return true;
}

bool parse_event_token(const std::string& tok, EventSpec& ev, bool& has_inline, std::string& err) {
    std::string lhs = tok;
    std::string rhs;
    bool has_rhs = false;
    const size_t eq = tok.find('=');
    if (eq != std::string::npos) {
        lhs = tok.substr(0, eq);
        rhs = tok.substr(eq + 1);
        has_rhs = true;
    }
    std::string idpart = lhs;
    std::string protopart;
    const size_t colon = lhs.find(':');
    if (colon != std::string::npos) {
        idpart = lhs.substr(0, colon);
        protopart = lhs.substr(colon + 1);
    }
    uint64_t idv = 0;
    if (!parse_uint(idpart, 0, 65535, idv)) {
        err = "invalid event id in '" + tok + "' (expected 0..65535, decimal or 0x hex)";
        return false;
    }
    ev.id = static_cast<uint16_t>(idv);
    if (!protopart.empty()) {
        if (!parse_proto(protopart, ev.proto)) {
            err = "invalid event protocol '" + protopart + "' in '" + tok + "' (expected udp|tcp|both)";
            return false;
        }
        ev.proto_override = true;
    }
    has_inline = has_rhs;
    if (has_rhs) {
        if (!parse_payload_spec(rhs, ev.payload, err)) {
            err = "event '" + lhs + "' payload: " + err;
            return false;
        }
    }
    return true;
}

bool is_valid_app_name(const std::string& app) {
    if (app.empty() || app.size() > 127) return false;
    for (const char c : app) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' ||
                        c == '-' || c == '.';
        if (!ok) return false;
    }
    return true;
}

// ---------------------------------------------------------------------------
// Finalize/validate config
// ---------------------------------------------------------------------------

bool finalize_config(const RawOpts& raw, Config& cfg, std::string& err) {
    if (raw.check_lib) {
        cfg.check_lib = true;
        cfg.allow_unverified_lib = raw.allow_unverified;
        return true;
    }

    if (!raw.has_app) { err = "missing required option --app"; return false; }
    if (!is_valid_app_name(raw.app)) {
        err = "--app must be 1..127 chars of [A-Za-z0-9_.-] (got '" + raw.app + "')";
        return false;
    }
    cfg.app = raw.app;

    if (!raw.has_service) { err = "missing required option --service"; return false; }
    uint64_t v = 0;
    if (!parse_uint(raw.service, 1, 65535, v)) { err = "--service must be an integer 1..65535 (got '" + raw.service + "')"; return false; }
    cfg.service = static_cast<uint16_t>(v);

    if (!raw.has_instance) { err = "missing required option --instance"; return false; }
    if (!parse_uint(raw.instance, 0, 65535, v)) { err = "--instance must be an integer 0..65535 (got '" + raw.instance + "')"; return false; }
    cfg.instance = static_cast<uint16_t>(v);

    if (raw.groups.empty()) { err = "at least one --group is required"; return false; }
    if (raw.groups.size() > kMaxGroups) { err = "too many --group values"; return false; }
    for (const std::string& g : raw.groups) {
        if (!parse_uint(g, 0, 65535, v)) { err = "invalid --group '" + g + "' (expected 0..65535, decimal or 0x hex)"; return false; }
        const uint16_t gv = static_cast<uint16_t>(v);
        bool dup = false;
        for (const uint16_t ex : cfg.groups) dup = dup || (ex == gv);
        if (!dup) cfg.groups.push_back(gv);
    }

    if (raw.events.empty()) { err = "at least one --event is required"; return false; }
    if (raw.events.size() > kMaxEvents) { err = "too many --event values (max 64)"; return false; }

    // Global/default payload: exactly one of --value / --hex / --file may be given.
    const int payload_sources = (raw.has_value ? 1 : 0) + (raw.has_hex ? 1 : 0) + (raw.has_file ? 1 : 0);
    if (payload_sources > 1) { err = "--value, --hex and --file are mutually exclusive"; return false; }
    std::vector<uint8_t> global_payload;
    bool has_global = false;
    std::string payload_err;
    if (raw.has_value) {
        global_payload.assign(raw.value.begin(), raw.value.end());
        has_global = true;
    } else if (raw.has_hex) {
        if (!parse_hex_bytes(raw.hex, global_payload, payload_err)) { err = "--hex: " + payload_err; return false; }
        has_global = true;
    } else if (raw.has_file) {
        if (!read_file_bytes(raw.file, kMaxPayload, global_payload, payload_err)) { err = "--file: " + payload_err; return false; }
        has_global = true;
    }

    if (!raw.has_reliability) cfg.reliability = Proto::Udp;
    else if (!parse_proto(raw.reliability, cfg.reliability)) {
        err = "--reliability must be udp, tcp or both (got '" + raw.reliability + "')";
        return false;
    }

    // Events: parse tokens, resolve payloads later (needs pulse/global decision).
    struct ParsedEvent {
        EventSpec spec;
        bool has_inline = false;
    };
    std::vector<ParsedEvent> parsed;
    parsed.reserve(raw.events.size());
    for (const std::string& tok : raw.events) {
        ParsedEvent pe;
        if (!parse_event_token(tok, pe.spec, pe.has_inline, err)) return false;
        for (const ParsedEvent& prev : parsed) {
            if (prev.spec.id == pe.spec.id) {
                err = "duplicate --event id " + std::to_string(pe.spec.id) +
                      " (the vendor map keeps the first protocol entry; the helper rejects duplicates)";
                return false;
            }
        }
        parsed.push_back(pe);
    }

    // Pulse mode is enabled when either pulse option is present. Both are required.
    const bool pulse = raw.has_pulse_high || raw.has_pulse_low;
    if (pulse) {
        if (!raw.has_pulse_high || !raw.has_pulse_low) {
            err = "pulse mode requires BOTH --pulse-high and --pulse-low";
            return false;
        }
        if (has_global) {
            err = "--value/--hex/--file cannot be combined with --pulse-high/--pulse-low; pulse payloads come from the pulse options";
            return false;
        }
        for (const ParsedEvent& pe : parsed) {
            if (pe.has_inline) {
                err = "inline payload on --event " + std::to_string(pe.spec.id) +
                      " is not allowed in pulse mode (all events use --pulse-high / --pulse-low)";
                return false;
            }
        }
        std::string pe;
        if (!parse_payload_spec(raw.pulse_high, cfg.pulse_high, pe)) { err = "--pulse-high: " + pe; return false; }
        if (!parse_payload_spec(raw.pulse_low, cfg.pulse_low, pe)) { err = "--pulse-low: " + pe; return false; }
        if (cfg.pulse_high.empty()) { err = "--pulse-high payload must not be empty"; return false; }
        if (cfg.pulse_low.empty()) { err = "--pulse-low payload must not be empty"; return false; }
        cfg.pulse_mode = true;
    }

    for (ParsedEvent& pe : parsed) {
        if (cfg.pulse_mode) {
            pe.spec.payload.clear();  // payload comes from the pulse phase
        } else if (pe.has_inline) {
            // already parsed
        } else if (has_global) {
            pe.spec.payload = global_payload;
        } else {
            err = "no payload for --event " + std::to_string(pe.spec.id) +
                  ": give an inline '=<payload>' or one of --value/--hex/--file";
            return false;
        }
        if (!cfg.pulse_mode) {
            if (pe.spec.payload.empty()) {
                err = "payload for --event " + std::to_string(pe.spec.id) + " is empty (must be 1..65535 bytes)";
                return false;
            }
            if (pe.spec.payload.size() > kMaxPayload) {
                err = "payload for --event " + std::to_string(pe.spec.id) + " is larger than 65535 bytes";
                return false;
            }
        }
        cfg.events.push_back(pe.spec);
    }

    // Numeric sending options.
    if (raw.has_count) {
        if (!parse_uint(raw.count, 1, 10000000, v)) { err = "--count must be an integer 1..10000000 (got '" + raw.count + "')"; return false; }
        cfg.count = v;
    } else {
        cfg.count = 1;
    }

    if (raw.has_gap) {
        if (!parse_uint(raw.gap, 1, 86400000, v)) { err = "--pulse-gap-ms must be an integer 1..86400000 (got '" + raw.gap + "')"; return false; }
        cfg.pulse_gap_ms = v;
    } else {
        cfg.pulse_gap_ms = 100;
    }

    bool interval_set = false;
    if (raw.has_interval) {
        if (!parse_uint(raw.interval, 0, 86400000, v)) { err = "--interval-ms must be an integer 0..86400000 (got '" + raw.interval + "')"; return false; }
        cfg.interval_ms = v;
        interval_set = true;
    }
    if (!interval_set) cfg.interval_ms = cfg.pulse_mode ? cfg.pulse_gap_ms : 100;
    if (cfg.pulse_mode) {
        if (cfg.interval_ms < cfg.pulse_gap_ms) {
            err = "--interval-ms (" + std::to_string(cfg.interval_ms) + ") must be >= --pulse-gap-ms (" +
                  std::to_string(cfg.pulse_gap_ms) + ") in pulse mode";
            return false;
        }
    } else if (raw.has_gap) {
        err = "--pulse-gap-ms is only valid together with --pulse-high and --pulse-low";
        return false;
    }

    if (raw.has_timeout) {
        if (!parse_uint(raw.timeout, 1, 3600000, v)) { err = "--timeout-ms must be an integer 1..3600000 (got '" + raw.timeout + "')"; return false; }
        cfg.timeout_ms = v;
    } else {
        cfg.timeout_ms = 8000;
    }
    if (raw.has_stop) {
        if (!parse_uint(raw.stop, 0, 3600000, v)) { err = "--stop-ms must be an integer 0..3600000 (got '" + raw.stop + "')"; return false; }
        cfg.stop_ms = v;
    } else {
        cfg.stop_ms = 300;
    }

    cfg.allow_unverified_lib = raw.allow_unverified;
    return true;
}

void print_plan(const Config& cfg) {
    log_info("config: app=%s service=%u(0x%04X) instance=%u(0x%04X)", cfg.app.c_str(), cfg.service, cfg.service,
             cfg.instance, cfg.instance);
    std::string groups;
    for (size_t i = 0; i < cfg.groups.size(); ++i) {
        if (i) groups += ",";
        groups += std::to_string(cfg.groups[i]);
    }
    log_info("config: groups=[%s] add_order=init -> add_group* -> add_event/add_event_by_protocol* -> start", groups.c_str());
    for (const EventSpec& ev : cfg.events) {
        if (ev.proto_override) {
            const auto internal = internal_reliability(ev.proto);
            log_info("config: event=%u proto=%s(internal=%d) via=add_event_by_protocol", ev.id, proto_name(ev.proto),
                     static_cast<int>(internal));
        } else {
            const auto internal = internal_reliability(cfg.reliability);
            log_info("config: event=%u proto=%s(internal=%d) via=add_event(global)", ev.id, proto_name(cfg.reliability),
                     static_cast<int>(internal));
        }
    }
    // Payload size sanity warnings: UDP single-datagram payloads above the usual
    // MTU budget are prone to IP fragmentation / rejection. Not a hard limit.
    if (cfg.pulse_mode) {
        const Proto p = cfg.reliability;
        if (p != Proto::Tcp) {
            if (cfg.pulse_high.size() > kUdpMtuWarn) log_warn("pulse_high payload_len=%zu exceeds %zu (UDP MTU budget); may fragment/fail", cfg.pulse_high.size(), kUdpMtuWarn);
            if (cfg.pulse_low.size() > kUdpMtuWarn) log_warn("pulse_low payload_len=%zu exceeds %zu (UDP MTU budget); may fragment/fail", cfg.pulse_low.size(), kUdpMtuWarn);
        }
    } else {
        for (const EventSpec& ev : cfg.events) {
            const Proto p = ev.proto_override ? ev.proto : cfg.reliability;
            if (p != Proto::Tcp && ev.payload.size() > kUdpMtuWarn) {
                log_warn("event=%u payload_len=%zu exceeds %zu (typical UDP MTU budget) on a UDP-capable protocol; "
                         "vsomeip may fragment or reject it (vendor library does not validate length)",
                         ev.id, ev.payload.size(), kUdpMtuWarn);
            }
        }
    }
    if (cfg.pulse_mode) {
        log_info("config: mode=pulse count=%" PRIu64 " interval_ms=%" PRIu64 " pulse_gap_ms=%" PRIu64
                 " timeout_ms=%" PRIu64 " stop_ms=%" PRIu64 " pulse_high_len=%zu pulse_low_len=%zu",
                 cfg.count, cfg.interval_ms, cfg.pulse_gap_ms, cfg.timeout_ms, cfg.stop_ms, cfg.pulse_high.size(),
                 cfg.pulse_low.size());
    } else if (cfg.events.size() == 1) {
        log_info("config: mode=normal count=%" PRIu64 " interval_ms=%" PRIu64 " timeout_ms=%" PRIu64
                 " stop_ms=%" PRIu64 " payload_len=%zu",
                 cfg.count, cfg.interval_ms, cfg.timeout_ms, cfg.stop_ms, cfg.events[0].payload.size());
    } else {
        log_info("config: mode=normal count=%" PRIu64 " interval_ms=%" PRIu64 " timeout_ms=%" PRIu64
                 " stop_ms=%" PRIu64 " events=%zu",
                 cfg.count, cfg.interval_ms, cfg.timeout_ms, cfg.stop_ms, cfg.events.size());
    }
}

// ---------------------------------------------------------------------------
// Loaded-library verification (/proc/self/maps + FNV-1a64 fingerprint)
// ---------------------------------------------------------------------------

bool find_loaded_lib(std::string& path, std::string& err) {
    FILE* f = std::fopen("/proc/self/maps", "r");
    if (!f) {
        err = std::string("cannot open /proc/self/maps: ") + std::strerror(errno);
        return false;
    }
    char line[4096];
    std::string found;
    const char* needle = "libsomeip.leapmotor.so";
    while (std::fgets(line, sizeof line, f)) {
        char* p = std::strstr(line, needle);
        if (!p) continue;
        char* q = p;
        while (q > line && q[-1] != ' ' && q[-1] != '\t' && q[-1] != '\n') --q;
        found.assign(q, p + std::strlen(needle));
        break;
    }
    std::fclose(f);
    if (found.empty()) {
        err = std::string(needle) + " is not mapped in /proc/self/maps";
        return false;
    }
    path = found;
    return true;
}

bool fingerprint_file(const std::string& path, uint64_t& size_out, uint64_t& fnv_out, std::string& err) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) {
        err = "cannot open mapped library '" + path + "': " + std::strerror(errno);
        return false;
    }
    uint64_t h = 0xcbf29ce484222325ULL;
    uint64_t total = 0;
    uint8_t buf[65536];
    for (;;) {
        const size_t n = std::fread(buf, 1, sizeof buf, f);
        for (size_t i = 0; i < n; ++i) {
            h ^= static_cast<uint64_t>(buf[i]);
            h *= 0x100000001b3ULL;
        }
        total += n;
        if (n < sizeof buf) {
            if (std::ferror(f)) {
                err = "read error on '" + path + "'";
                std::fclose(f);
                return false;
            }
            break;
        }
    }
    std::fclose(f);
    size_out = total;
    fnv_out = h;
    return true;
}

// Returns true when the helper may continue. `verified` reports fingerprint match.
bool verify_loaded_lib(bool allow_unverified, bool& verified) {
    verified = false;
    std::string path;
    std::string err;
    if (!find_loaded_lib(path, err)) {
        log_err("lib_check: FAILED: %s", err.c_str());
        return false;
    }
    uint64_t size = 0, fnv = 0;
    if (!fingerprint_file(path, size, fnv, err)) {
        log_err("lib_check: FAILED: %s", err.c_str());
        return false;
    }
    verified = (size == kExpectedLibSize && fnv == kExpectedLibFnv1a64);
    log_info("lib_check: mapped_path=%s size=%" PRIu64 " fnv1a64=0x%016" PRIX64, path.c_str(), size, fnv);
    log_info("lib_check: expected_size=%" PRIu64 " expected_fnv1a64=0x%016" PRIX64 " match=%s", kExpectedLibSize,
             kExpectedLibFnv1a64, verified ? "yes" : "NO");
    if (verified) {
        log_info("lib_check: OK (this is the build the reconstructed ABI in someip_abi.hpp was derived from)");
        return true;
    }
    log_warn("lib_check: the loaded libsomeip.leapmotor.so is NOT the build this ABI was derived from.");
    log_warn("lib_check: struct layout/flag offsets may differ; calling it could crash or silently misbehave.");
    if (allow_unverified) {
        log_warn("lib_check: continuing because --allow-unverified-lib was given");
        return true;
    }
    log_err("lib_check: refusing to continue (use --allow-unverified-lib only for a known-compatible build)");
    return false;
}

// ---------------------------------------------------------------------------
// Caller-owned publisher object (vendor exported ctor; no fixed `this` offset)
// ---------------------------------------------------------------------------

struct PubObject {
    leap_someip_pub* pub = nullptr;
};

// Zero-fill storage, run the vendor ctor @0x6c80, then verify that the ctor
// really produced the map/set end-node self pointers and cleared the flags.
// This is an on-device ABI self-check independent of the file fingerprint.
bool construct_pub(PubObject& out, std::string& err) {
    void* mem = ::operator new(sizeof(leap_someip_pub), std::nothrow);
    if (!mem) {
        err = "out of memory";
        return false;
    }
    std::memset(mem, 0, sizeof(leap_someip_pub));
    // Vendor ctor initializes all members, but intentionally does not write
    // every padding byte (0x80..0x87 etc.); storage was zeroed first.
    out.pub = ::new (mem) leap_someip_pub();
    return true;
}

bool check_pub_layout(const leap_someip_pub* pub, std::string& err) {
    const uint8_t* s = pub->storage;
    uintptr_t map_begin = 0, set_begin = 0;
    std::memcpy(&map_begin, s + 0x30, sizeof map_begin);
    std::memcpy(&set_begin, s + 0x48, sizeof set_begin);
    const uintptr_t map_end = reinterpret_cast<uintptr_t>(s + pub_layout::kOffMapEndNode);
    const uintptr_t set_end = reinterpret_cast<uintptr_t>(s + pub_layout::kOffSetEndNode);
    if (map_begin != map_end || set_begin != set_end) {
        err = "caller-constructed object layout mismatch: vendor ctor did not initialise map/set end nodes as "
              "expected (map_begin=" + std::to_string(map_begin) + " expected=" + std::to_string(map_end) +
              ", set_begin=" + std::to_string(set_begin) + " expected=" + std::to_string(set_end) + ")";
        return false;
    }
    if (pub->storage[pub_layout::kOffStarted] != 0 || pub->storage[pub_layout::kOffErrorExit] != 0 ||
        pub->storage[pub_layout::kOffRegistered] != 0) {
        err = "caller-constructed object flags are not zero after ctor";
        return false;
    }
    return true;
}

inline uint8_t read_flag(const leap_someip_pub* pub, size_t off) {
    return __atomic_load_n(reinterpret_cast<const uint8_t*>(pub->storage + off), __ATOMIC_ACQUIRE);
}

inline bool read_registered(const leap_someip_pub* pub) {
    return read_flag(pub, pub_layout::kOffRegistered) != 0;
}

// ---------------------------------------------------------------------------
// Waiting / sleeping / sending
// ---------------------------------------------------------------------------

// Wait until registered flag == 1, poll every 5 ms. Returns true when set.
// On return false: timed_out tells whether the deadline expired; if neither
// timed_out nor success, g_stop was raised.
bool wait_registered(const leap_someip_pub* pub, uint64_t timeout_ms, int64_t& waited_ms, bool& timed_out) {
    const int64_t start = mono_ns();
    const int64_t deadline = start + static_cast<int64_t>(timeout_ms) * 1000000LL;
    timed_out = false;
    for (;;) {
        if (read_registered(pub)) {
            waited_ms = (mono_ns() - start) / 1000000LL;
            return true;
        }
        if (g_stop) {
            waited_ms = (mono_ns() - start) / 1000000LL;
            return false;
        }
        const int64_t now = mono_ns();
        if (now >= deadline) {
            waited_ms = (mono_ns() - start) / 1000000LL;
            timed_out = true;
            return false;
        }
        int64_t remain = deadline - now;
        if (remain > 5000000LL) remain = 5000000LL;
        timespec ts;
        ts.tv_sec = static_cast<time_t>(remain / 1000000000LL);
        ts.tv_nsec = static_cast<long>(remain % 1000000000LL);
        nanosleep(&ts, nullptr);
    }
}

// Sleep until an absolute CLOCK_MONOTONIC deadline (no cumulative drift).
// Returns early when a stop signal is pending.
void sleep_until_ns(int64_t deadline_ns) {
    timespec ts;
    ts.tv_sec = static_cast<time_t>(deadline_ns / 1000000000LL);
    ts.tv_nsec = static_cast<long>(deadline_ns % 1000000000LL);
    while (!g_stop) {
        const int rc = clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, nullptr);
        if (rc == 0) break;
        if (rc != EINTR) break;
    }
}

struct SendStats {
    uint64_t issued = 0;     // notify() calls made while registered was observed set before and after
    uint64_t uncertain = 0;  // notify() called, but registered became 0 immediately after -> delivery not guaranteed
    uint64_t lost_reg = 0;   // registration was 0 and not recovered; the scheduled notify was NOT called
};

// Send one notify. Returns false if the schedule must stop (registration lost).
bool send_one(leap_someip_pub* pub, const Config& cfg, const EventSpec& ev, const std::vector<uint8_t>& payload,
              uint64_t cycle, const char* phase, int64_t due_ns, int64_t origin_ns, SendStats& st) {
    if (g_stop) return false;
    if (!read_registered(pub)) {
        const int64_t before = mono_ns();
        log_info("notify_wait: event=%u cycle=%" PRIu64 " phase=%s registered=0; re-waiting up to timeout_ms=%" PRIu64,
                 ev.id, cycle, phase, cfg.timeout_ms);
        int64_t waited_ms = 0;
        bool timed_out = false;
        const bool ok = wait_registered(pub, cfg.timeout_ms, waited_ms, timed_out);
        if (!ok || !read_registered(pub)) {
            st.lost_reg++;
            log_err("notify_abort: event=%u cycle=%" PRIu64 " phase=%s registration not recovered "
                    "(waited_ms=%lld timed_out=%d stop_signal=%d); notify() NOT called",
                    ev.id, cycle, phase, static_cast<long long>(waited_ms), timed_out ? 1 : 0, g_stop ? 1 : 0);
            return false;
        }
        log_info("registered: recovered yes waited_ms=%lld (re-wait started at %.3f ms)", static_cast<long long>(waited_ms),
                 static_cast<double>(before - g_t0_ns) / 1e6);
    }
    const int64_t t_send = mono_ns();
    pub->notify(ev.id, payload.data(), static_cast<uint32_t>(payload.size()));
    const int64_t t_after = mono_ns();
    const uint8_t reg_after = read_flag(pub, pub_layout::kOffRegistered);
    const double due_ms = static_cast<double>(due_ns - origin_ns) / 1e6;
    const double at_ms = static_cast<double>(t_send - origin_ns) / 1e6;
    double lag_ms = (static_cast<double>(t_send - due_ns)) / 1e6;
    if (lag_ms < 0.0) lag_ms = 0.0;
    if (reg_after == 0) {
        st.uncertain++;
        log_err("notify: event=%u cycle=%" PRIu64 " phase=%s len=%zu due_ms=%.3f at_ms=%.3f lag_ms=%.3f "
                "registered_before=1 registered_after=0 (vendor notify() returned but registration dropped; "
                "delivery NOT guaranteed; remaining sends skipped)",
                ev.id, cycle, phase, payload.size(), due_ms, at_ms, lag_ms);
        return false;
    }
    st.issued++;
    log_info("notify: event=%u cycle=%" PRIu64 " phase=%s len=%zu due_ms=%.3f at_ms=%.3f lag_ms=%.3f "
             "call_us=%lld registered_before=1 registered_after=1",
             ev.id, cycle, phase, payload.size(), due_ms, at_ms, lag_ms,
             static_cast<long long>((t_after - t_send) / 1000LL));
    return true;
}

int run_schedule(leap_someip_pub* pub, const Config& cfg, SendStats& st) {
    const int64_t origin = mono_ns();
    log_info("send: begin mode=%s count=%" PRIu64 " events=%zu origin_ms=%.3f", cfg.pulse_mode ? "pulse" : "normal",
             cfg.count, cfg.events.size(), static_cast<double>(origin - g_t0_ns) / 1e6);
    int64_t cycle_start = origin;

    for (uint64_t cycle = 1; cycle <= cfg.count; ++cycle) {
        if (g_stop) return EXIT_INTERRUPTED;
        if (!cfg.pulse_mode) {
            for (const EventSpec& ev : cfg.events) {
                if (!send_one(pub, cfg, ev, ev.payload, cycle, "data", cycle_start, origin, st)) {
                    return g_stop ? EXIT_INTERRUPTED : EXIT_LOST_REG;
                }
            }
            if (cycle < cfg.count) {
                cycle_start += static_cast<int64_t>(cfg.interval_ms) * 1000000LL;
                sleep_until_ns(cycle_start);
            }
        } else {
            // High phase at the cycle start.
            for (const EventSpec& ev : cfg.events) {
                if (!send_one(pub, cfg, ev, cfg.pulse_high, cycle, "high", cycle_start, origin, st)) {
                    return g_stop ? EXIT_INTERRUPTED : EXIT_LOST_REG;
                }
            }
            // Low phase at cycle start + gap (absolute).
            const int64_t low_due = cycle_start + static_cast<int64_t>(cfg.pulse_gap_ms) * 1000000LL;
            sleep_until_ns(low_due);
            if (g_stop) return EXIT_INTERRUPTED;
            for (const EventSpec& ev : cfg.events) {
                if (!send_one(pub, cfg, ev, cfg.pulse_low, cycle, "low", low_due, origin, st)) {
                    return g_stop ? EXIT_INTERRUPTED : EXIT_LOST_REG;
                }
            }
            if (cycle < cfg.count) {
                cycle_start += static_cast<int64_t>(cfg.interval_ms) * 1000000LL;
                sleep_until_ns(cycle_start);
            }
        }
    }
    return EXIT_OK;
}

void on_signal(int) {
    g_stop = 1;
}

void install_signal_handlers() {
    struct sigaction sa;
    std::memset(&sa, 0, sizeof sa);
    sa.sa_handler = &on_signal;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0;  // deliberately no SA_RESTART: interrupt nanosleep so shutdown is prompt
    sigaction(SIGINT, &sa, nullptr);
    sigaction(SIGTERM, &sa, nullptr);
    sigaction(SIGHUP, &sa, nullptr);
    std::signal(SIGPIPE, SIG_IGN);
}

}  // namespace

int main(int argc, char** argv) {
    g_t0_ns = mono_ns();
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    std::setvbuf(stderr, nullptr, _IONBF, 0);

    RawOpts raw;
    std::string err;
    if (!parse_raw(argc, argv, raw, err)) {
        std::fprintf(stderr, "someip_pub_enhanced: usage error: %s\n", err.c_str());
        std::fprintf(stderr, "Try 'someip_pub_enhanced --help'.\n");
        return EXIT_USAGE;
    }
    if (raw.help) {
        print_usage();
        return EXIT_OK;
    }
    if (raw.version) {
        print_version();
        return EXIT_OK;
    }
    if (raw.check_lib && (raw.has_app || raw.has_service || raw.has_instance || !raw.groups.empty() || !raw.events.empty())) {
        std::fprintf(stderr, "someip_pub_enhanced: --check-lib cannot be combined with publish options\n");
        return EXIT_USAGE;
    }

    Config cfg;
    if (!finalize_config(raw, cfg, err)) {
        std::fprintf(stderr, "someip_pub_enhanced: usage error: %s\n", err.c_str());
        std::fprintf(stderr, "Try 'someip_pub_enhanced --help'.\n");
        return EXIT_USAGE;
    }

    log_info("someip_pub_enhanced %s starting (pid=%d)", kVersion, static_cast<int>(getpid()));

    // 1. Verify which libsomeip build the dynamic linker actually mapped.
    bool lib_verified = false;
    if (!verify_loaded_lib(cfg.allow_unverified_lib, lib_verified)) {
        log_err("result: FAILED lib_check exit=%d", EXIT_LIB);
        return EXIT_LIB;
    }

    // 2. Construct a caller-owned publisher object via the vendor exported ctor
    //    and validate its layout on the live library.
    PubObject obj;
    if (!construct_pub(obj, err)) {
        log_err("ctor: FAILED: %s", err.c_str());
        log_err("result: FAILED ctor exit=%d", EXIT_LIB);
        return EXIT_LIB;
    }
    leap_someip_pub* pub = obj.pub;
    log_info("ctor: leap_someip_pub() returned this=%p (caller-owned object, vendor ctor @0x6c80 via dynamic symbol)", static_cast<void*>(pub));

    if (!check_pub_layout(pub, err)) {
        log_err("abi_check: FAILED: %s", err.c_str());
        log_err("result: FAILED abi_check exit=%d", EXIT_LIB);
        return EXIT_LIB;
    }
    log_info("abi_check: OK map_end_node_self_ptr=yes set_end_node_self_ptr=yes flags(started=0,error_exit=0,registered=0)");

    if (cfg.check_lib) {
        log_info("check_lib: OK lib_fingerprint=%s", lib_verified ? "verified" : "UNVERIFIED(override)");
        log_info("result: OK check_lib exit=%d", EXIT_OK);
        return EXIT_OK;
    }

    install_signal_handlers();
    print_plan(cfg);

    // 3. init(someip_info): struct carries the ALREADY MAPPED internal reliability.
    leapmotor::someip_info info;
    info.serviceId = cfg.service;
    info.instanceId = cfg.instance;
    info.appName = cfg.app;
    info.reliability = static_cast<uint8_t>(internal_reliability(cfg.reliability));
    log_info("init: calling lib init(app=%s service=%u instance=%u reliability=%s->internal=%u) "
             "(blocks while lp_someip_route_state != 1; vendor behaviour)",
             cfg.app.c_str(), cfg.service, cfg.instance, proto_name(cfg.reliability), static_cast<unsigned>(info.reliability));
    const int64_t init_t0 = mono_ns();
    const bool init_ok = pub->init(info);
    log_info("init: returned %s after %.3f ms", init_ok ? "true" : "false", static_cast<double>(mono_ns() - init_t0) / 1e6);
    if (!init_ok) {
        log_err("init: FAILED (vendor application->init() returned false: bad/missing vsomeip config, appName not in config, "
                "or appName already in use; the helper does NOT call start()/notify())");
        log_err("result: FAILED init exit=%d", EXIT_INIT);
        return EXIT_INIT;
    }

    // 4. Register groups and events strictly BEFORE start().
    for (const uint16_t g : cfg.groups) {
        pub->add_group(g);
        log_info("add_group: group=%u ok", g);
    }
    for (const EventSpec& ev : cfg.events) {
        if (ev.proto_override) {
            const auto internal = internal_reliability(ev.proto);
            pub->add_event_by_protocol(ev.id, internal);
            log_info("add_event_by_protocol: event=%u proto=%s internal=%d ok (must precede start)", ev.id,
                     proto_name(ev.proto), static_cast<int>(internal));
        } else {
            pub->add_event(ev.id);
            log_info("add_event: event=%u uses global internal=%d ok (must precede start)", ev.id,
                     static_cast<int>(internal_reliability(cfg.reliability)));
        }
    }

    // 5. start(): asynchronous. Returns before registration completes.
    pub->start();
    const int64_t start_t0 = mono_ns();
    log_info("start: called (returns before registration; started_flag=%u)", static_cast<unsigned>(read_flag(pub, pub_layout::kOffStarted)));

    // 6. Wait for the library's own state callback to set `registered` (+0xBA).
    int64_t waited_ms = 0;
    bool timed_out = false;
    const bool reg_ok = wait_registered(pub, cfg.timeout_ms, waited_ms, timed_out);
    if (reg_ok && read_registered(pub)) {
        log_info("registered: yes waited_ms=%lld (since start() %.3f ms) -> ready to notify", static_cast<long long>(waited_ms),
                 static_cast<double>(mono_ns() - start_t0) / 1e6);
    } else if (timed_out) {
        log_err("registered: TIMEOUT after %" PRIu64 " ms (waited_ms=%lld; started=%u error_exit=%u registered=%u). "
                "No notify was sent. Likely: appName conflict, missing config/route, or vsomeip offer not completing.",
                cfg.timeout_ms, static_cast<long long>(waited_ms),
                static_cast<unsigned>(read_flag(pub, pub_layout::kOffStarted)),
                static_cast<unsigned>(read_flag(pub, pub_layout::kOffErrorExit)),
                static_cast<unsigned>(read_flag(pub, pub_layout::kOffRegistered)));
        log_info("stop: calling lib stop() after registration timeout");
        pub->stop();
        log_err("result: FAILED registered_timeout exit=%d", EXIT_REG_TIMEOUT);
        return EXIT_REG_TIMEOUT;
    } else {
        log_warn("registered: wait interrupted by signal before registration (waited_ms=%lld)", static_cast<long long>(waited_ms));
        log_info("stop: calling lib stop() after interrupt");
        pub->stop();
        log_err("result: INTERRUPTED before registered exit=%d", EXIT_INTERRUPTED);
        return EXIT_INTERRUPTED;
    }

    // 7. Send.
    SendStats st;
    int code = run_schedule(pub, cfg, st);

    // 8. Grace wait so vsomeip can flush the last frame, then paired stop().
    if (cfg.stop_ms > 0 && !g_stop) {
        log_info("stop: waiting stop_ms=%" PRIu64 " grace before lib stop()", cfg.stop_ms);
        sleep_until_ns(mono_ns() + static_cast<int64_t>(cfg.stop_ms) * 1000000LL);
    }
    log_info("stop: calling lib stop() (issued=%" PRIu64 " uncertain=%" PRIu64 " lost_reg=%" PRIu64 ")",
             st.issued, st.uncertain, st.lost_reg);
    pub->stop();
    const uint8_t started_after = read_flag(pub, pub_layout::kOffStarted);
    const uint8_t registered_after = read_flag(pub, pub_layout::kOffRegistered);
    log_info("stop: returned started_flag=%u registered_flag=%u (object intentionally not destroyed; process exit cleans up)",
             static_cast<unsigned>(started_after), static_cast<unsigned>(registered_after));

    if (g_stop) {
        code = EXIT_INTERRUPTED;
    } else if (code == EXIT_OK && started_after != 0) {
        log_err("stop: vendor stop() did not clear started flag");
        code = EXIT_INTERNAL;
    }

    const char* verdict = "FAILED";
    if (code == EXIT_OK) verdict = "OK";
    else if (code == EXIT_INTERRUPTED) verdict = "INTERRUPTED";
    else if (code == EXIT_LOST_REG) verdict = "FAILED registration_lost";

    // Summary. Exit 0 only means: every notify was issued while `registered` was
    // observed set before AND after the vendor call. Delivery is NOT acknowledged.
    log_info("result: %s exit=%d cycles=%" PRIu64 " events=%zu notifies_issued=%" PRIu64 " uncertain=%" PRIu64
             " lost_reg=%" PRIu64 " lib_fingerprint=%s delivery_ack=none(vsomeip notify is fire-and-forget)",
             verdict, code, cfg.count, cfg.events.size(), st.issued, st.uncertain, st.lost_reg,
             lib_verified ? "verified" : "UNVERIFIED(override)");

    if (code != EXIT_OK) {
        std::fprintf(stderr, "someip_pub_enhanced: %s (exit=%d)\n", verdict, code);
    }
    return code;
}
