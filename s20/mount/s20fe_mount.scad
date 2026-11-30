// Galaxy S20 FE holder for openpilot on the car's EON magnetic mount (landscape, screen to the driver, rear camera to
// the road). FrEON-style: the body is split into three pieces (two end U's that slide onto the phone from each end and
// a middle ring), each joint bolted (2x M3 through lugs on the top and bottom walls); the EON mount's device piece
// (EON_Magnetic_Mount_V3_EON_Chinese_Pins.stl, its magnets hold it on the half that stays on the windshield) sits on
// the tongue on top: the tongue fills the piece's 8.2 mm channel (its "F" side) and its two M3 screws go down through
// the piece into the tongue (M3 x 16, self-tapping into the 2.6 mm pilots). Its magnet face then looks forward and up
// at the windshield, 21.5 deg from the phone's plane, as on the EON.
//
// Render one part: openscad -D 'part="1"' -o s20fe_mount_1.stl s20fe_mount.scad   (part = 1 | 2 | 3 | all)
// Print in PETG or ASA (PLA softens behind the windshield in summer), 0.2 mm layers, 4 walls, 30 % infill; every
// piece lies on its back plate (max 60 x 98 mm on the bed), support only under the fin on the middle piece.
//
// Phone in the holder, seen from the driver: the camera island is top left, the side buttons on the top edge (left
// half), the USB-C port at the right end. openpilot needs the camera within +-4 deg left/right of straight ahead.
//
// MEASURE YOUR PHONE: the camera island and button positions below are from the S20 FE drawings, check them with a
// ruler and change the numbers before printing (the window and cut-outs are generous on purpose).

part = "all";
eon_piece = "EON_Magnetic_Mount_V3_EON_Chinese_Pins.stl";  // only for the "all" view (not in the repo)

/* [Phone: Galaxy S20 FE, no case] */
phone_l = 159.8;   // long side (x)
phone_w = 74.5;    // short side (z)
phone_t = 8.4;     // thickness without the camera bump (y)
clear = 0.4;       // play around the phone (add 1 mm foam / TPU pads inside if it rattles)

/* [Camera island on the back, in the holder (driver's view)] */
cam_x0 = 8;        // from the left end of the phone to the island
cam_len = 40;      // island length along the phone (measured: 4 cm)
cam_top = 8;       // from the top edge of the phone to the island
cam_h = 20;        // island height (measured: 2 cm)
cam_margin = 2.5;  // extra opening around the island (the ultra-wide's 123 deg clear, and some room for a position error)
cam_bump = 1.7;    // how far the island stands out of the phone's back (the window's edge is only air + back - this
                   // above the island, so the 123 deg ultra-wide does not see it: 0.5 mm x tan 61.5 = 0.9 mm < margin)

/* [Side buttons on the top edge, USB-C at the right end] */
btn_x0 = 20;       // button relief in the top wall, from the left end
btn_x1 = 92;
btn_relief = 1.2;  // the wall is this much thinner over the buttons
usb_w = 16;        // USB-C / speaker opening in the right end wall (z), centred

/* [Body] */
wall = 1.6;        // side and end walls: 4 lines of a 0.4 mm nozzle (light: it hangs on magnets)
lip = 2.6;         // lip over the screen edge
back = 1.6;        // back plate
air = 0.6;         // play behind the phone (2.5 with a fan: its air spreads in the gap)
// where the pieces meet (from the left end of the phone), and each joint's lug length per side: the first joint is
// right of the camera window, its top lugs end before the EON piece; the second is right of the pad
splits = [[54.5, 6], [110, 8]];

/* [Joint: 2x M3 x 20 + nut, through lugs on the top and bottom walls] */
lug_h = 8.4;       // top lugs, from the phone pocket up (as before the walls got thinner: 2.4 wall + 6)
rail_h = 7;        // the bottom rail under the bottom wall
shell = 1.6;       // the bottom rail is hollow (closed) except at the joints: walls this thick (2 at its rounded edges)
round_r = 3;       // outer edges and corners rounded
m3 = 3.4;
m3_nut = 6.4;      // nut trap across flats + play
m3_pilot = 2.6;    // self-tapping M3

/* [Fan: 40 x 40 mm, 5 V] */
vents = false;         // fan hole, its screw holes and the exhaust slots in the back plate; off: solid
bottom_vents = true;   // air slots in the bottom wall
fan = 40;
fan_hole = 32;     // screw spacing (30 mm fan: 30 / 24)
fan_x = 80;        // fan centre from the left end of the phone
fan_z = 34;        // fan centre from the bottom edge of the phone

/* [EON mount piece (measured from the STL)] */
// in its own coordinates: x across (centre 19.225), A = its channel's thickness direction, B = its screw axis
eon_tilt = 21.47;        // A and B are its y and z turned by this much
eon_hole_dx = 13.5;      // its two M3 holes, centred
eon_hole_a = 10.455;     // the holes' axis (A)
eon_chan_a = [7.2, 15.35];  // its channel (A), open towards +B ...
eon_chan_b = 19.8;       // ... to its floor (B); the floor rounds up within 9.6 mm of its ends
eon_tips_b = 25.6;       // the furthest its prongs reach (B): the pad stays below
eon_groove = [13.85, 18.3];  // the channel's floor is deeper (B) from this A to the channel's wall
eon_slot_a = [17.25, 19.75];  // its second, thin slot (A), between its two prongs ...
eon_slot_b = 18.2;       // ... to its floor (B), the full width
eon_slot_w = 27.5;       // across
play = 0.25;             // around the tongue
tongue_w = 18.6;         // across (the channel's flat floor is 19.6 mm)
neck_h = 6.4;            // pad (the neck under the EON piece), from the phone pocket up: as before (2.4 wall + 4)
mount_x = 80.2;          // piece centre from the left end of the phone (the phone's middle)

$fn = 48;
eps = 0.01;

// derived
in_l = phone_l + 2 * clear;
in_w = phone_w + 2 * clear;
in_t = phone_t + clear;
y_back = in_t + air;                 // inner face of the back plate
y_out = y_back + back;               // outer face of the back plate
z_pad = in_w + neck_h;               // pad top, just below the piece's prongs
// the EON piece's own coordinates -> ours: its A (towards the driver) is our -y with the channel's road-side wall
// (+ play) at the back plate's outer face, so the tongue starts on the print bed; its B (screw axis) points down
function eon_y(a) = y_out + eon_chan_a[0] + play - a;
function eon_z(b) = z_pad + eon_tips_b + 0.3 - b;
function lip_t() = 1.6;              // lip thickness at the screen

// a box with all edges and corners rounded (r), at pos
module rcube(pos, size, r) {
  r = min(r, size[0] / 2, size[1] / 2, size[2] / 2);
  translate(pos) hull() for (x = [r, size[0] - r], y = [r, size[1] - r], z = [r, size[2] - r]) translate([x, y, z]) sphere(r = r, $fn = 24);
}

module rounded_box(size, r) {
  hull() for (x = [r, size[0] - r], z = [r, size[2] - r])
    translate([x, 0, z]) rotate([-90, 0, 0]) cylinder(r = r, h = size[1]);
}

// ---------- the whole body (phone pocket: x 0..in_l, z 0..in_w, y 0..in_t; y = 0 is the screen side) ----------
module body_solid() {
  // the main box, all its outer edges rounded
  intersection() {
    union() {
      // back plate, closed at both ends
      translate([-wall, y_back, -wall]) cube([in_l + 2 * wall, back, in_w + 2 * wall]);
      // standoffs behind the phone: strips along the bottom and top and at both ends
      translate([-wall, in_t, -wall]) cube([in_l + 2 * wall, air + eps, wall + 3]);
      translate([-wall, in_t, in_w - 3]) cube([in_l + 2 * wall, air + eps, wall + 3]);
      for (x = [-wall, in_l - 3]) translate([x, in_t, -wall]) cube([wall + 3, air + eps, in_w + 2 * wall]);
      // bottom, top and end walls up to the screen side
      for (z = [-wall, in_w]) translate([-wall, -lip_t(), z]) cube([in_l + 2 * wall, y_back + lip_t(), wall]);
      for (x = [-wall, in_l]) translate([x, -lip_t(), -wall]) cube([wall, y_back + lip_t(), in_w + 2 * wall]);
      // lip over the screen edge
      translate([0, -lip_t(), 0]) difference() {
        translate([-wall, 0, -wall]) cube([in_l + 2 * wall, lip_t(), in_w + 2 * wall]);
        translate([lip, -1, lip]) cube([in_l - 2 * lip, lip_t() + 2, in_w - 2 * lip]);
      }
      // the bottom: a rail the lugs' depth along the whole length, flat underneath (the joints' bolts run inside it)
      translate([-wall, -lip_t(), -wall - rail_h]) cube([in_l + 2 * wall, y_out + lip_t(), rail_h + eps]);
    }
    rcube([-wall, -lip_t(), -wall - rail_h], [in_l + 2 * wall, y_out + lip_t(), in_w + 2 * wall + rail_h], round_r);
  }
  // pad on the top wall (its full depth) and the joint lugs on top: rounded, their bottoms sunk into the wall
  rcube([mount_x - 14.25, -lip_t(), in_w], [28.5, y_out + lip_t(), neck_h], 1.5);
  for (s = splits) rcube([s[0] - s[1], -lip_t(), in_w], [2 * s[1], y_out + lip_t(), lug_h], 1.5);
  // the tongue for the EON piece's channel, its front part reaching into the deeper floor, and the fin in its thin
  // slot: male in every female (the fin prints as a ledge: support under it)
  ty0 = eon_y(eon_chan_a[1] - play);
  rcube([mount_x - tongue_w / 2, ty0, z_pad - 2], [tongue_w, eon_y(eon_chan_a[0] + play) - ty0, eon_z(eon_chan_b + 0.3) - z_pad + 2], 1);
  rcube([mount_x - tongue_w / 2, ty0, z_pad - 2], [tongue_w, eon_y(eon_groove[0] + play) - ty0, eon_z(eon_groove[1] + 0.3) - z_pad + 2], 0.6);
  fy0 = eon_y(eon_slot_a[1] - play);
  rcube([mount_x - eon_slot_w / 2, fy0, z_pad - 2], [eon_slot_w, eon_y(eon_slot_a[0] + play) - fy0, eon_z(eon_slot_b + 0.3) - z_pad + 2], 0.5);
}

module body_cuts() {
  // phone pocket
  cube([in_l, in_t, in_w]);
  // camera window through the standoffs and the back plate: the island and cam_margin around it, chamfered 1 mm
  // outwards; open towards the first joint at the island's height, so the island slides in with the left piece
  // (it stands out further than the gap behind the phone)
  hull() {
    translate([cam_x0 - cam_margin, in_t - eps, in_w - cam_top - cam_h - cam_margin])
      cube([splits[0][0] + 1 - (cam_x0 - cam_margin), eps, cam_h + 2 * cam_margin]);
    translate([cam_x0 - cam_margin - 1, y_out + eps, in_w - cam_top - cam_h - cam_margin - 1])
      cube([splits[0][0] + 2 - (cam_x0 - cam_margin), eps, cam_h + 2 * cam_margin + 2]);
  }
  // side buttons: a relief inside the top wall (they are not pressed when the phone shifts up)
  translate([btn_x0, 0, in_w - 1]) cube([btn_x1 - btn_x0, in_t, 1 + btn_relief]);
  // USB-C / speaker opening in the right end wall and lip
  translate([in_l - lip - 1, -lip_t() - 1, in_w / 2 - usb_w / 2]) cube([lip + wall + 2, in_t + lip_t() + 1, usb_w]);
  if (vents) {
    // fan: air hole and screw holes (M3 self-tapping)
    translate([fan_x, y_back - 1, fan_z]) rotate([-90, 0, 0]) cylinder(d = fan - 2, h = back + 2);
    for (dx = [-1, 1], dz = [-1, 1])
      translate([fan_x + dx * fan_hole / 2, y_back - 1, fan_z + dz * fan_hole / 2]) rotate([-90, 0, 0]) cylinder(d = m3_pilot, h = back + 2);
    // exhaust slots right of the fan
    for (i = [0 : 4]) translate([fan_x + fan / 2 + 8 + i * 8, y_back - 1, 14]) cube([4, back + 2, in_w - 28]);
  }
  // the bottom rail hollow (closed inside), solid around the joints' bolts
  let(cut = [for (sp = splits) [sp[0] - sp[1] - 10, sp[0] + sp[1] + 9]], xs = concat([-wall + round_r + shell], [for (c = cut) each c], [in_l + wall - round_r - shell]))
    for (k = [0 : 2 : len(xs) - 1]) if (xs[k + 1] - xs[k] > 4)
      translate([xs[k], -lip_t() + 2, -wall - rail_h + shell]) cube([xs[k + 1] - xs[k], y_out + lip_t() - 4, rail_h - shell]);
  // air slots through the bottom wall and rail (none at the joints' bolts)
  if (bottom_vents) for (i = [0 : 7]) let(x = 12 + i * 18) if (len([for (s = splits) if (x + 10 > s[0] - s[1] - 8 && x < s[0] + s[1] + 8) 1]) == 0)
    translate([x, 1.5, -wall - rail_h - 1]) cube([10, in_t - 3, wall + rail_h + 2]);
  // EON piece screws: pilots straight down into the pad (its screw axis is the pad's normal)
  for (dx = [-1, 1]) translate([mount_x + dx * eon_hole_dx / 2, eon_y(eon_hole_a), in_w + 1.2]) cylinder(d = m3_pilot, h = 40);
  // joint bolts along x: on top through both lugs with a nut trap in the right one; at the bottom inside the rail,
  // the head and the nut in pockets open to the underside (the nut drops in from below and cannot turn)
  jy = (y_out - lip_t()) / 2;
  for (s = splits) {
    zt = in_w + 2.4 + (lug_h - 2.4) / 2;
    translate([s[0] - s[1] - 1, jy, zt]) rotate([0, 90, 0]) cylinder(d = m3, h = 2 * s[1] + 2);
    translate([s[0] + s[1] - 3, jy, zt]) rotate([0, 90, 0]) rotate([0, 0, 30]) cylinder(d = m3_nut / cos(30), h = 4, $fn = 6);
    zb = -wall - rail_h + 3.3;  // nut and head pockets end 1.6 mm or more under the phone
    translate([s[0] - s[1], jy, zb]) rotate([0, 90, 0]) cylinder(d = m3, h = 2 * s[1] + 4);
    translate([s[0] - s[1] - 7, jy - 3.5, -wall - rail_h - 1]) cube([7, 7, zb + 3.2 - (-wall - rail_h - 1)]);  // head
    hull() for (dz = [0, -rail_h]) translate([s[0] + s[1], jy, zb + dz]) rotate([0, 90, 0]) rotate([0, 0, 30])
      cylinder(d = m3_nut / cos(30), h = 3, $fn = 6);                                               // nut
    translate([s[0] + s[1] + 3, jy - 2, -wall - rail_h - 1]) cube([3, 4, zb + 2 - (-wall - rail_h - 1)]);  // bolt tip
  }
}

module body() { difference() { body_solid(); body_cuts(); } }

// piece i (1..3): between the joints
module piece(i) {
  x0 = i == 1 ? -50 : splits[i - 2][0];
  x1 = i == 3 ? 250 : splits[i - 1][0];
  intersection() { body(); translate([x0, -50, -50]) cube([x1 - x0, 100, 200]); }
}

// the EON piece where it sits on the tongue (turned half round about its A axis: its x runs the other way)
module eon_piece_placed() {
  b = [0, cos(eon_tilt), sin(eon_tilt)];       // its screw axis, in its own coordinates
  a = [0, -sin(eon_tilt), cos(eon_tilt)];      // its channel's thickness direction (towards the driver)
  multmatrix([[-1, 0, 0, mount_x + 19.225],
              [0, -a[1], -a[2], eon_y(0)],
              [0, -b[1], -b[2], eon_z(0)],
              [0, 0, 0, 1]]) import(eon_piece);
}

// print orientations: back plate on the bed
for (i = [1 : 3]) if (part == str(i)) rotate([-90, 0, 0]) translate([0, -y_out, 0]) piece(i);
if (part == "body") body();
if (part == "exploded") for (i = [1 : 3]) color(["SteelBlue", "CadetBlue", "LightSteelBlue"][i - 1]) translate([(i - 1) * 25, 0, 0]) piece(i);
if (part == "eon_check") intersection() { body(); eon_piece_placed(); }  // must be empty
if (part == "all") {
  for (i = [1 : 3]) color(["SteelBlue", "CadetBlue", "LightSteelBlue"][i - 1]) translate([(i - 1) * 0.5, 0, 0]) piece(i);
  %translate([clear, clear * 0.5, clear]) cube([phone_l, phone_t, phone_w]);  // the phone
  color("Orange") eon_piece_placed();
}
