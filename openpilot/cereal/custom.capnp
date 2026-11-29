using Cxx = import "/include/c++.capnp";
$Cxx.namespace("cereal");

@0xb526ba661d550a59;

# custom.capnp: a home for empty structs reserved for custom forks
# These structs are guaranteed to remain reserved and empty in mainline
# cereal, so use these if you want custom events in your fork.

# DO rename the structs
# DON'T change the identifier (e.g. @0x81c2f05a394cf4af)

# s20: g_blinker MAD buttons (s20/controls/mad.py, card -> controlsd)
struct S20Mad @0x81c2f05a394cf4af {
  enabled @0 :Bool;          # MadModeEnabled and the car supports it
  longEngaged @1 :Bool;      # SET/RES engaged longitudinal (steering alone: false)
  autoResumeArmed @2 :Bool;  # gas may resume longitudinal after a brake
  mainOn @3 :Bool;           # cruise MAIN
  vCruiseKph @4 :Float32;    # set speed (255 when not engaged)
}

# s20: g_blinker's lane change / NOO state (s20/glb/desire_helper.py in modeld), the fields g_blinker put on lateralPlan
struct S20Noo @0xaedffd8f31e7b55d {
  active @0 :Bool;                    # g_blinker's DesireHelper is in use (lane change assist / NOO / remote on)
  nooTurnDirection @1 :Int8;          # -1 left, 1 right turn steering desire
  nooLaneChangeDirection @2 :Int8;    # -1 / 1 NOO (or remote) virtual blinker
  nooCurrentLane @3 :Int8;
  nooTargetLane @4 :Int8;
  nooCameraLaneCount @5 :Int8;
  nooRouteLaneCount @6 :Int8;
  nooLaneChangeReason @7 :Text;
  remoteDirection @8 :Int8;           # latched remote lane request
  desire @9 :UInt8;
  poseTrusted @10 :Bool;              # the nav app's position follows the car (NavigationPoseTrust)
  nooDriverCancel @11 :Bool;          # opposite torque / blinker, hard cancel or stale guidance
}

struct CustomReserved2 @0xf35cc4560bbf6ec2 {
}

struct CustomReserved3 @0xda96579883444c35 {
}

struct CustomReserved4 @0x80ae746ee2596b11 {
}

struct CustomReserved5 @0xa5cd762cd951a455 {
}

struct CustomReserved6 @0xf98d843bfd7004a3 {
}

struct CustomReserved7 @0xb86e6369214c01c8 {
}

struct CustomReserved8 @0xf416ec09499d9d19 {
}

struct CustomReserved9 @0xa1680744031fdb2d {
}

struct CustomReserved10 @0xcb9fd56c7057593a {
}

struct CustomReserved11 @0xc2243c65e0340384 {
}

struct CustomReserved12 @0x9ccdc8676701b412 {
}

struct CustomReserved13 @0xcd96dafb67a082d0 {
}

struct CustomReserved14 @0xb057204d7deadf3f {
}

struct CustomReserved15 @0xbd443b539493bc68 {
}

struct CustomReserved16 @0xfc6241ed8877b611 {
}

struct CustomReserved17 @0xa30662f84033036c {
}

struct CustomReserved18 @0xc86a3d38d13eb3ef {
}

struct CustomReserved19 @0xa4f1eb3323f5f582 {
}
