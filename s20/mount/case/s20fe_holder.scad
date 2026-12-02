// Galaxy S20 FE holder for openpilot on the EON magnetic mount, for resin printing (2.5 mm walls).
// Landscape, screen to the driver, rear camera to the road. The phone (battery out) lies inside a tray: its back 10 mm
// over a 2.5 mm back plate (thermal pad + a small heatsink in between), its bottom edge and both ends closed under 2 mm
// lips (the end pieces are the covers that hold it), its top edge open between them (side buttons). A 60 mm fan is screwed to the back plate's outside over its air hole; the back plate is open
// only there and in front of the lenses.
// Three pieces (each fits a 120 x 67 x 76 mm resin printer standing on its joint face): the two ends slide onto the
// phone's ends, the middle one (EON post) between them; each joint is held by two M3 x 12 bolts along the top and
// bottom walls, their heads and nuts in pockets open to the back (they come out again: the phone can be taken out). The EON mount's device piece sits on the top edge: a post under it,
// the tongue in its channel and the fin in its thin slot (from s20fe_mount.scad), its two M3 screws through it into
// the tongue; its magnet face looks up and leans 21.5 deg towards the windshield.
//
// Frame: x up (top edge), y along the phone (the camera end at +y, on the driver's left), z towards the driver
// (back plate's outside at z = 0, the screen at z 16.9).
// Parts: openscad -D 'part="body"' (whole, for checks) | "add" | "cuts" | "eon" (the EON piece where it sits).
// The EON piece's foot pocket and the split into two halves are done by build.py (needs the piece's STL).
part = "body";
eon_piece = "eon_piece.stl";

/* phone: Galaxy S20 FE */
ph_l = 159.8; ph_w = 74.5; ph_t = 8.4;
c_side = 0.6; c_end = 0.8; c_t = 0.4;     // play per side (resin shrinks 0.5..1 %: not tight)
/* camera island on the back: from the camera end and from the top edge, size, height */
cam_from_end = 8; cam_from_top = 8; cam_len = 40; cam_h = 20; cam_bump = 1.7; cam_margin = 2;
lens_from_end = [14, 28, 42];             // the three lenses' centres along the island

/* body */
wall = 2.5;        // side and end walls
floor_t = 2.5;     // back plate
gap = 10.0;        // space between the back plate and the phone's back (thermal pad + heatsink)
lip = 1.5;         // lips over the screen's long edges
end_lip = 3.0;     // lips over the screen's ends (the covers): over the bezel only, clear of the front camera
lip_t = 2.0;
ledge = 5.5;       // ledges under the phone's back along both long edges and both ends (solid: the joints' bolts run in them)
r_out = 2.0;       // outer edges rounded
/* fan: 60 mm, its screws 50 mm apart; the hole and the fan clear the camera's view and the EON piece */
fan = 60; fan_t = 15; fan_hole = 57; fan_screw = 50; fan_y = -13;
/* side buttons on the top edge: from the camera end */
btn_from_end = [18, 94];
cover_cam = 20; cover_usb = 80;   // the top edge is covered this far from the case's camera end and USB end, open between (side buttons)
/* USB-C / speaker / mic opening in the USB end wall, vents for the fan's air */
usb_w = 44; usb_h = 6.4;
/* joints between the three pieces: 2 x M3 x 12 each, along y in the top and bottom walls' solid part */
joints_y = [-27.5, 27.5]; bolt_z = 6.0; bolt_l = 12;
m3 = 3.4; m3_nut = 6.4;
/* box on the back at the USB end, one piece with the back plate: inside 26 (along) x 60 (across), 24 deep from the
   phone's back, open to the space behind the phone, closed outside (2.5 mm walls and bottom) */
box_in = [60, 26, 24]; box_wall = 2.5; box_r = 3;

/* EON mount piece (measured, as in s20fe_mount.scad) */
eon_tilt = 21.47; eon_hole_dx = 13.5; eon_hole_a = 10.455; eon_chan_a = [7.2, 15.35]; eon_chan_b = 19.8;
eon_tips_b = 25.6; eon_groove = [13.85, 18.3]; eon_slot_a = [17.25, 19.75]; eon_slot_b = 18.2; eon_slot_w = 27.5;
play = 0.25; tongue_w = 18.6; m3_pilot = 2.6;
o_in_w = 75.3; o_neck = 6.4; o_yout = 11.0; o_mount_x = 80.2; o_zpad = o_in_w + o_neck;

$fn = 48; eps = 0.01;

// derived
hx = ph_w / 2 + c_side;                  // pocket half width (x)
hy = ph_l / 2 + c_end;                   // pocket half length (y)
zb = floor_t + gap;                      // phone's back
zf = zb + ph_t + c_t;                    // phone's front (screen)
ztop = zf + lip_t;                       // body's front face
ox_out = hx + wall;                      // outer half width
oy_out = hy + wall;                      // outer half length
lens_x = ph_w / 2 - cam_from_top - cam_h / 2;
box_y1 = -hy + box_in[1];               // the box's inside: y -hy .. box_y1 (from the phone's USB end), x +-30
box_z0 = zb - box_in[2];                // the inside's bottom (below the back plate); the box's outside is box_wall lower
lens_y = [for (d = lens_from_end) ph_l / 2 - d];
lens_z = zb - cam_bump;
// EON piece: its tongue top (x_base) keeps the piece's foot clear of the fan (x <= 30) and its head 3.9 mm over the
// top wall; the post under it reaches from the phone's back 6.4 mm towards the back plate, the foot goes on through
// the back plate (pocket, build.py) and 5.6 mm past it, towards the windshield, beside the fan
mount_y = 0;
x_base = 44.8;
post_face = zb - o_neck;
post_top = x_base - 1.2;
function eon_y(a) = o_yout + eon_chan_a[0] + play - a;
function eon_z(b) = o_zpad + eon_tips_b + 0.3 - b;
ox = x_base - o_yout; oy = mount_y - o_mount_x; oz = o_zpad + post_face;
module old2new() multmatrix([[0, 1, 0, ox], [1, 0, 0, oy], [0, 0, -1, oz], [0, 0, 0, 1]]) children();

module rbox(p0, p1, r) {   // box with rounded vertical and horizontal edges
  r = min(r, (p1[0] - p0[0]) / 2, (p1[1] - p0[1]) / 2, (p1[2] - p0[2]) / 2);
  hull() for (x = [p0[0] + r, p1[0] - r], y = [p0[1] + r, p1[1] - r], z = [p0[2] + r, p1[2] - r]) translate([x, y, z]) sphere(r = r, $fn = 20);
}
module rcube(pos, size, r) {
  r = min(r, size[0] / 2, size[1] / 2, size[2] / 2);
  translate(pos) hull() for (x = [r, size[0] - r], y = [r, size[1] - r], z = [r, size[2] - r]) translate([x, y, z]) sphere(r = r, $fn = 16);
}

module tongue_old() {
  ty0 = eon_y(eon_chan_a[1] - play);
  rcube([o_mount_x - tongue_w / 2, ty0, o_zpad - 2], [tongue_w, eon_y(eon_chan_a[0] + play) - ty0, eon_z(eon_chan_b + 0.3) - o_zpad + 2], 1);
  rcube([o_mount_x - tongue_w / 2, ty0, o_zpad - 2], [tongue_w, eon_y(eon_groove[0] + play) - ty0, eon_z(eon_groove[1] + 0.3) - o_zpad + 2], 0.6);
  fy0 = eon_y(eon_slot_a[1] - play);
  rcube([o_mount_x - eon_slot_w / 2, fy0, o_zpad - 2], [eon_slot_w, eon_y(eon_slot_a[0] + play) - fy0, eon_z(eon_slot_b + 0.3) - o_zpad + 2], 0.5);
}
module pilots_old() for (dx = [-1, 1]) translate([o_mount_x + dx * eon_hole_dx / 2, eon_y(eon_hole_a), o_in_w + 1.2]) cylinder(d = m3_pilot, h = 40, $fn = 24);
module eon_placed_old() {
  b = [0, cos(eon_tilt), sin(eon_tilt)]; a = [0, -sin(eon_tilt), cos(eon_tilt)];
  multmatrix([[-1, 0, 0, o_mount_x + 19.225], [0, -a[1], -a[2], eon_y(0)], [0, -b[1], -b[2], eon_z(0)], [0, 0, 0, 1]]) import(eon_piece);
}

// the tray: back plate, walls, ledges, lips
module body_solid() {
  rbox([-ox_out, -oy_out, 0], [ox_out, oy_out, ztop], r_out);
  // the box on the back (walls and bottom; it overlaps the back plate so they are one piece)
  // its outside edges and corners rounded (box_r); its top runs into the back plate square
  let(x0 = -box_in[0] / 2 - box_wall, x1 = box_in[0] / 2 + box_wall, y0 = -oy_out, y1 = box_y1 + box_wall, z0 = box_z0 - box_wall, z1 = floor_t)
    hull() for (x = [x0 + box_r, x1 - box_r], y = [y0 + box_r, y1 - box_r]) {
      translate([x, y, z0 + box_r]) sphere(r = box_r, $fn = 32);
      translate([x, y, z1 - eps]) cylinder(r = box_r, h = eps, $fn = 32);
    }
}
module body_cuts() {
  // phone pocket (through the front, under the lips) and the air gap under it, inside the ledges
  translate([-hx, -hy, zb]) cube([2 * hx, 2 * hy, zf - zb]);
  translate([-hx + lip, -hy + end_lip, zf - eps]) cube([2 * (hx - lip), 2 * (hy - end_lip), lip_t + 1]);
  translate([-hx + ledge, -hy + ledge, floor_t]) cube([2 * (hx - ledge), 2 * (hy - ledge), gap + eps]);
  // the top edge is open between the two end covers (the side buttons can be pressed): the top wall and its lip end
  // 0.5 mm over the phone's back plane there
  translate([hx - lip - eps, -oy_out + cover_usb, zb + 0.5]) cube([lip + wall + 2, 2 * oy_out - cover_usb - cover_cam, ztop]);
  // USB end: USB-C, speaker and mic, across the phone's thickness
  translate([-usb_w / 2, -oy_out - 1, (zb + zf) / 2 - usb_h / 2]) cube([usb_w, wall + 2, usb_h]);
  // the box's inside: 60 x 26 x 24 from the phone's back down (through the back plate and the end ledge)
  translate([-box_in[0] / 2, -hy, box_z0]) cube([box_in[0], box_in[1], zb - box_z0 + eps]);
  // fan: air hole and 4 screw holes (the fan's own self-tapping screws, from the outside)
  translate([0, fan_y, -1]) cylinder(d = fan_hole, h = floor_t + 2, $fn = 96);
  for (dx = [-1, 1], dy = [-1, 1]) translate([dx * fan_screw / 2, fan_y + dy * fan_screw / 2, -1]) cylinder(d = m3, h = floor_t + 2);
  // camera: what the lenses see, from the island down through the space and the back plate (and the walls'
  // lower part where the cone reaches them). Ultra-wide (first lens from the end): the openpilot wide frame, 47 deg
  // up/down and 60 deg along, + 1 mm. Main (second lens): the road frame, 13 deg up/down and 20 deg along, + 30 %.
  cone(lens_y[0], 1.07, 1.70);
  cone(lens_y[1], 0.30, 0.47);
  // and the whole island (40 x 20 mm) + 2 mm around it, straight through the back plate
  translate([ph_w / 2 - cam_from_top - cam_h - cam_margin, ph_l / 2 - cam_from_end - cam_len - cam_margin, -1])
    cube([cam_h + 2 * cam_margin, cam_len + 2 * cam_margin, lens_z + 1]);
  // joints: bolt hole along y, the head's pocket on one side and the nut's slot on the other, both open to the back
  bx = hx - ledge / 2 + wall / 2;   // middle of the wall + ledge
  for (j = joints_y, sx = [-1, 1]) {
    translate([sx * bx, j - bolt_l / 2 - 1, bolt_z]) rotate([-90, 0, 0]) cylinder(d = m3, h = bolt_l + 2);
    translate([sx * bx, j - bolt_l / 2 - 4, bolt_z]) rotate([-90, 0, 0]) cylinder(d = 6.2, h = 4);              // head
    hull() for (z = [bolt_z, -1]) translate([sx * bx, j - bolt_l / 2 - 4, z]) rotate([-90, 0, 0]) cylinder(d = 6.2, h = 4);
    hull() for (z = [bolt_z, -1]) translate([sx * bx, j + bolt_l / 2 - 3, z]) rotate([-90, 0, 0]) rotate([0, 0, 30]) cylinder(d = m3_nut / cos(30), h = 2.8, $fn = 6);  // nut
  }
}
module cone(ly, kx, ky) {
  d = lens_z + 1;
  hull() {
    translate([lens_x - 4, ly - 4, lens_z - eps]) cube([8, 8, eps]);
    translate([lens_x - kx * d - 1, ly - ky * d - 1, -1]) cube([2 * (kx * d + 1), 2 * (ky * d + 1), eps]);
  }
}
module add() {
  // post under the EON piece, on the top wall and its ledge, then its tongue and fin
  translate([hx - ledge, mount_y - 14.25, post_face]) cube([post_top - (hx - ledge), 28.5, o_neck]);
  old2new() tongue_old();
}
module cuts() {
  old2new() pilots_old();
}
module body() difference() { union() { difference() { body_solid(); body_cuts(); } add(); } cuts(); }

if (part == "body") body();
if (part == "shell") difference() { body_solid(); body_cuts(); }
if (part == "add") add();
if (part == "cuts") cuts();
if (part == "eon") old2new() eon_placed_old();
if (part == "phone") translate([-ph_w / 2, -ph_l / 2, zb]) cube([ph_w, ph_l, ph_t]);
if (part == "island") translate([ph_w / 2 - cam_from_top - cam_h, ph_l / 2 - cam_from_end - cam_len, zb - cam_bump]) cube([cam_h, cam_len, cam_bump]);
if (part == "fanbody") translate([-fan / 2, fan_y - fan / 2, -fan_t]) cube([fan, fan, fan_t]);   // outside
