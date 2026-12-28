// someip_abi.hpp - reconstructed ABI for libsomeip.leapmotor.so (arm64-v8a).
//
// This is NOT a vendor header. Everything here was derived offline from the
// disassembly of the exact library build described below. It intentionally
// declares ONLY what the helper needs; no vendor source is required.
//
// Verified against:
//   libsomeip.leapmotor.so  68,944 bytes
//   SHA-256 E9949AD76C6833EE92FFA1596AAE67CB41C5CCE75843E4BC94B7E92720627A05
//   FNV-1a64 0xFB6FF44A3DD473F1
//
// Evidence (see FEASIBILITY.md for the full listing references):
//   * leap_someip_pub::init(leapmotor::someip_info) @0x7074 takes
//       x0 = this, x1 = pointer to someip_info (indirect because it holds
//       a non-trivial std::string).
//       ldr w8,[x22]        -> serviceId@0, instanceId@2 copied to this+0x60
//       add x23,x22,#8      -> appName std::string@8 copied to this+0x68
//       ldrb w8,[x22,#32]   -> reliability@32 stored to this+0x80
//       returns bool in w0 (1 = application->init() succeeded, 0 = failed)
//   * leap_someip_pub::leap_someip_pub() @0x6c80 is exported and initializes
//       the whole object (map @0x30, set @0x48, string @0x68, mutex @0x90,
//       thread @0x88, flags @0xB8..0xBA) without touching any global state.
//       It does NOT clear bytes 0x80..0x87 nor 0xBB.., so the storage must be
//       zero-filled before construction.
//   * Object layout recovered from ctor/dtor/methods:
//       +0x00 shared_ptr<application> (16)
//       +0x10 shared_ptr<runtime>     (16)
//       +0x20 shared_ptr<payload>     (16)
//       +0x30 std::map<uint16,reliability_type_e>  (24; end_node at +0x38)
//       +0x48 std::set<uint16>                     (24; end_node at +0x50)
//       +0x60 uint16 serviceId
//       +0x62 uint16 instanceId
//       +0x68 std::string appName (24)
//       +0x80 uint8  reliability (already mapped internal vsomeip value)
//       +0x88 std::thread (8)
//       +0x90 std::mutex  (40, 0x90..0xB7)
//       +0xB8 bool started
//       +0xB9 bool error_exit
//       +0xBA bool registered   <- written by on_state_cbk @0x7ae8, read by notify @0x8058
//   * All exported methods operate only on `this`; static locals used for
//     logging live at library-global addresses and are touched independently.
//     Therefore a caller-owned object constructed with the exported ctor is a
//     valid instance and the helper does NOT need the fixed global `this`
//     offset (base+0x20028) that assets/pubinit relies on.
//
// The helper is linked directly against libsomeip.leapmotor.so; the C++
// symbols below resolve to the vendor library's exported mangled names:
//   _ZN15leap_someip_pubC1Ev
//   _ZN15leap_someip_pub4initEN9leapmotor11someip_infoE
//   _ZN15leap_someip_pub9add_groupEt
//   _ZN15leap_someip_pub9add_eventEt
//   _ZN15leap_someip_pub21add_event_by_protocolEtN10vsomeip_v318reliability_type_eE
//   _ZN15leap_someip_pub5startEv
//   _ZN15leap_someip_pub6notifyEtPKhj
//   _ZN15leap_someip_pub4stopEv

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace vsomeip_v3 {

// vsomeip's reliability_type_e as used by libsomeip.leapmotor.so.
// The numeric values were recovered from the JNI mapping at 0x52a8..0x52c0
// and 0x56a4..0x56cc (the helper only ever passes these internal values):
//   Java/CLI "udp"  (1) -> 2  (UNRELIABLE)
//   Java/CLI "tcp"  (2) -> 1  (RELIABLE)
//   Java/CLI "both" (3) -> 3  (RELIABLE_AND_UNRELIABLE)
enum reliability_type_e : int {
    RELIABLE = 1,
    UNRELIABLE = 2,
    RELIABLE_AND_UNRELIABLE = 3,
};

}  // namespace vsomeip_v3

namespace leapmotor {

// 40-byte C++ struct, passed to init() indirectly (pointer in x1).
// Layout matches the arm64 libc++ ABI used by the vendor library.
struct someip_info {
    uint16_t serviceId;   // +0x00
    uint16_t instanceId;  // +0x02
    std::string appName;  // +0x08 (sizeof(std::string) == 24)
    uint8_t reliability;  // +0x20 internal vsomeip value, NOT the Java 1/2/3 value
};

}  // namespace leapmotor

static_assert(sizeof(std::string) == 24,
              "libsomeip.leapmotor.so was built against the arm64 libc++ std::string (24 bytes)");
static_assert(sizeof(leapmotor::someip_info) == 40,
              "leapmotor::someip_info must be 40 bytes");
static_assert(__builtin_offsetof(leapmotor::someip_info, appName) == 8,
              "appName must live at +0x08");
static_assert(__builtin_offsetof(leapmotor::someip_info, reliability) == 32,
              "reliability must live at +0x20");

// Caller-owned instance of the vendor's leap_someip_pub.
//
// The class is declared with an opaque storage blob because the vendor class
// layout is private. `this` == &storage[0]. The member function declarations
// exist only so the compiler emits calls to the vendor's exported mangled
// symbols; the bodies live in libsomeip.leapmotor.so. Our sizeof() is 512,
// which is larger than the vendor object (behaviour touches at most +186),
// so the exported constructor safely writes inside the allocation.
//
// Do NOT delete through this type (no destructor is declared); the helper
// intentionally leaks the instance after stop(), because the vendor's
// background thread is detached by stop() and may still reference `this`.
class leap_someip_pub {
public:
    leap_someip_pub();
    bool init(leapmotor::someip_info info);
    void add_group(uint16_t group);
    void add_event(uint16_t event);
    void add_event_by_protocol(uint16_t event, vsomeip_v3::reliability_type_e reliability);
    void start();
    void notify(uint16_t event, const uint8_t* data, uint32_t len);
    void stop();

    alignas(8) uint8_t storage[512];
};

namespace pub_layout {

constexpr std::size_t kStorageBytes = 512;
constexpr std::size_t kOffMapEndNode = 0x38;   // ctor stores this+0x38 at this+0x30
constexpr std::size_t kOffSetEndNode = 0x50;   // ctor stores this+0x50 at this+0x48
constexpr std::size_t kOffReliability = 0x80;
constexpr std::size_t kOffStarted = 0xB8;
constexpr std::size_t kOffErrorExit = 0xB9;
constexpr std::size_t kOffRegistered = 0xBA;
constexpr std::size_t kMaxTouchedOffset = 0xBA + 1;

}  // namespace pub_layout

static_assert(sizeof(leap_someip_pub) >= pub_layout::kStorageBytes, "storage");
