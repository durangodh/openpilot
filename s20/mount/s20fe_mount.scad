// Galaxy S20 FE holder for openpilot on the car's EON magnetic mount (landscape, screen to the driver, rear camera to
// the road). FrEON-style: the body is split into two U halves that slide onto the phone from each end and are bolted
// together (2x M3 through lugs on the top and bottom walls); the EON mount's device piece
// (EON_Magnetic_Mount_V3_EON_Chinese_Pins.stl, its magnets hold it on the half that stays on the windshield) is screwed
// onto the pad on top with its own two M3 holes (M3 x 12, self-tapping into the 2.6 mm pilots, or heat-set inserts).
// The pad's top is the piece's flat face, its pilots are under the piece's holes, so the phone sits as the EON did.
//
// Render one part: openscad -D 'part="left"' -o s20fe_mount_left.stl s20fe_mount.scad   (part = left | right | all)
// Print in PETG or ASA (PLA softens behind the windshield in summer), 0.2 mm layers, 4 walls, 30 % infill, no
// supports: both halves lie on their back plate.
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
cam_len = 41;      // island length along the phone
cam_top = 8;       // from the top edge of the phone to the island
cam_h = 26;        // island height
cam_margin = 4;    // extra opening around the island
cam_fov = 130;     // the window edges stay out of this cone (ultra-wide 123 deg)

/* [Side buttons on the top edge, USB-C at the right end] */
btn_x0 = 20;       // button relief in the top wall, from the left end
btn_x1 = 92;
btn_relief = 1.2;  // the wall is this much thinner over the buttons
usb_w = 16;        // USB-C / speaker opening in the right end wall (z), centred

/* [Body] */
wall = 2.4;        // side and end walls
lip = 2.6;         // lip over the screen edge
back = 3.0;        // back plate
air = 2.5;         // air gap between the phone back and the back plate (fan air spreads in it)
split_x = 110;     // where the two halves meet (from the left end of the phone): right of the fan, clear of the pad

/* [Joint: 2x M3 x 20 + nut, through lugs on the top and bottom walls] */
lug_l = 8;         // each half's lug along x
lug_h = 6;         // out from the wall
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
eon_tilt = 21.47;        // its screw axis leans this much from its base plate's normal
eon_w = 28.5;            // its width (x) at the pad
eon_hole_dx = 13.5;      // its two M3 holes, centred
eon_hole_a = 10.455;     // in its own coordinates: the holes' axis, front-to-back (A) ...
eon_back_a = 8.25;       // ... the furthest forward its part behind the phone comes (A): = the back plate's outer face
eon_face_b = 14.078;     // ... and its flat face along the screw axis (B)
// the fillet between its flat face and its part behind the phone, (A, B) in its own coordinates: cut into the pad
// (0.3 mm play), so the piece also keys in front to back
eon_fillet = [[7.5, 10.4], [8.25, 10.8], [8.66, 11], [9.11, 11.5], [9.62, 12], [10.27, 12.5], [11.17, 13],
              [12.91, 13.5], [14.3, 13.9], [14.6, 14.2], [7.5, 14.2]];
pad_h = 6;               // pad above the top wall (screw depth: pad + wall)
mount_x = 80.2;          // piece centre from the left end of the phone (the phone's middle)

$fn = 48;
eps = 0.01;

// derived
in_l = phone_l + 2 * clear;
in_w = phone_w + 2 * clear;
in_t = phone_t + clear;
y_back = in_t + air;                 // inner face of the back plate
y_out = y_back + back;               // outer face of the back plate
z_top = in_w + wall + pad_h;         // pad top = the EON piece's flat face
// the EON piece's own coordinates -> ours: its x is ours (centred on mount_x), its A (front to back, towards the
// driver) is our -y, its B (screw axis) our +z
function eon_y(a) = y_out + eon_back_a - a;
function eon_z(b) = z_top - eon_face_b + b;
function lip_t() = 1.6;              // lip thickness at the screen

module rounded_box(size, r) {
  hull() for (x = [r, size[0] - r], z = [r, size[2] - r])
    translate([x, 0, z]) rotate([-90, 0, 0]) cylinder(r = r, h = size[1]);
}

// ---------- the whole body (phone pocket: x 0..in_l, z 0..in_w, y 0..in_t; y = 0 is the screen side) ----------
module body_solid() {
  // back plate, closed at both ends
  translate([-wall, y_back, -wall]) rounded_box([in_l + 2 * wall, back, in_w + 2 * wall], 4);
  // air-gap standoffs: strips along the bottom and top and at both ends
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
  // pad for the EON piece, the top wall's full depth
  translate([mount_x - eon_w / 2, -lip_t(), in_w]) cube([eon_w, y_out + lip_t(), wall + pad_h]);
  // joint lugs on the top and bottom walls, one on each side of the split
  for (z = [in_w + wall - eps, -wall - lug_h + eps]) translate([split_x - lug_l, -lip_t(), z]) cube([2 * lug_l, y_out + lip_t(), lug_h]);
}

module body_cuts() {
  // phone pocket
  cube([in_l, in_t, in_w]);
  // camera window through the standoffs and the back plate, widening outwards at cam_fov / 2 from the island so the
  // ultra-wide (123 deg) does not see the edges; open to the top
  hull() {
    translate([cam_x0 - cam_margin, in_t - eps, in_w - cam_top - cam_h - cam_margin])
      cube([cam_len + 2 * cam_margin, eps, cam_h + cam_top + cam_margin + wall + 1]);
    grow = (air + back + 1) * tan(cam_fov / 2);
    translate([cam_x0 - cam_margin - grow, y_out + 1, in_w - cam_top - cam_h - cam_margin - grow])
      cube([cam_len + 2 * cam_margin + 2 * grow, eps, cam_h + cam_top + cam_margin + grow + wall + 1]);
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
  // air slots in the bottom wall (none under the joint lugs)
  if (bottom_vents) for (i = [0 : 7]) let(x = 12 + i * 18) if (x + 10 < split_x - lug_l - 2 || x > split_x + lug_l + 2)
    translate([x, 1.5, -wall - 1]) cube([10, in_t - 3, wall + 2]);
  // EON piece screws: pilots straight down into the pad (its screw axis is the pad's normal)
  for (dx = [-1, 1]) translate([mount_x + dx * eon_hole_dx / 2, eon_y(eon_hole_a), in_w + 0.6]) cylinder(d = m3_pilot, h = wall + pad_h);
  // its fillet
  translate([mount_x - eon_w / 2 - 0.5, 0, 0]) rotate([90, 0, 90]) linear_extrude(eon_w + 1)
    offset(r = 0.3) polygon([for (p = eon_fillet) [eon_y(p[0]), eon_z(p[1])]]);
  // joint bolts along x through both lugs, a nut trap in the right lug
  for (z = [in_w + wall + lug_h / 2, -wall - lug_h / 2]) {
    translate([split_x - lug_l - 1, (y_out - lip_t()) / 2, z]) rotate([0, 90, 0]) cylinder(d = m3, h = 2 * lug_l + 2);
    translate([split_x + lug_l - 3, (y_out - lip_t()) / 2, z]) rotate([0, 90, 0]) rotate([0, 0, 30]) cylinder(d = m3_nut / cos(30), h = 4, $fn = 6);
  }
}

module body() { difference() { body_solid(); body_cuts(); } }

module half(right) {
  intersection() {
    body();
    if (right) translate([split_x, -50, -50]) cube([200, 100, 200]);
    else translate([-50, -50, -50]) cube([split_x + 50, 100, 200]);
  }
}

// the EON piece where it sits on the pad: its x along ours, its screw axis straight up, its base plate to the road
module eon_piece_placed() {
  b = [0, cos(eon_tilt), sin(eon_tilt)];       // its screw axis, in its own coordinates
  a = [0, -sin(eon_tilt), cos(eon_tilt)];      // its face's front-to-back direction (towards the driver)
  multmatrix([[1, 0, 0, mount_x - 19.225],
              [0, -a[1], -a[2], eon_y(0)],
              [0, b[1], b[2], eon_z(0)],
              [0, 0, 0, 1]]) import(eon_piece);
}

// print orientations: back plate on the bed
if (part == "left") rotate([-90, 0, 0]) translate([0, -y_out, 0]) half(false);
if (part == "right") rotate([-90, 0, 0]) translate([0, -y_out, 0]) half(true);
if (part == "body") body();
if (part == "exploded") { color("SteelBlue") half(false); color("CadetBlue") translate([25, 0, 0]) half(true); }
if (part == "eon_check") intersection() { body(); eon_piece_placed(); }  // must be empty
if (part == "all") {
  color("SteelBlue") half(false);
  color("CadetBlue") translate([0.5, 0, 0]) half(true);
  %translate([clear, clear * 0.5, clear]) cube([phone_l, phone_t, phone_w]);  // the phone
  color("Orange") eon_piece_placed();
}
