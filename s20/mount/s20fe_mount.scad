// Galaxy S20 FE windshield mount for openpilot (landscape, screen to the driver, rear camera to the road).
// Three parts: the windshield base (3M VHB tape on the glass), the cradle (hangs from the base on an M5 hinge, holds
// the phone, carries a 40 mm fan on the back) and the end cap (closes the USB-C end, 2x M3 screws).
//
// Render one part: openscad -D 'part="base"' -o base.stl s20fe_mount.scad   (part = base | cradle | cap | all)
// Print in PETG or ASA (PLA softens behind the windshield in summer), 0.2 mm layers, 4 walls, 30 % infill.
//
// Phone in the cradle, seen from the driver: the camera island is top left, the side buttons on the top edge
// (left half), the USB-C port at the right end. openpilot needs the camera within +-4 deg left/right of straight ahead
// and about -5..+10 deg up/down (calibrationd.py limits): the hinge sets the pitch, stick the base square to the car.
//
// MEASURE YOUR PHONE: the camera island and button positions below are from the S20 FE drawings, check them with a
// ruler and change the numbers before printing (the window and cut-outs are generous on purpose).

part = "all";

/* [Phone: Galaxy S20 FE, no case] */
phone_l = 159.8;   // long side (x)
phone_w = 74.5;    // short side (z)
phone_t = 8.4;     // thickness without the camera bump (y)
clear = 0.4;       // play around the phone (add 1 mm foam / TPU pads inside if it rattles)

/* [Camera island on the back, in the cradle (driver's view)] */
cam_x0 = 8;        // from the left end of the phone to the island
cam_len = 41;      // island length along the phone
cam_top = 8;       // from the top edge of the phone to the island
cam_h = 26;        // island height
cam_margin = 4;    // extra opening around the island
cam_fov = 130;     // the window edges stay out of this cone (ultra-wide 123 deg)

/* [Side buttons on the top edge, USB-C at the right end] */
btn_x0 = 20;       // button cut-out in the top wall, from the left end
btn_x1 = 92;
btn_relief = 1.2;  // the wall is this much thinner over the buttons
usb_w = 16;        // USB-C / speaker opening in the end cap (z), centred

/* [Cradle] */
wall = 2.4;        // side walls
lip = 2.6;         // lip over the screen edge
back = 3.0;        // back plate
air = 2.5;         // air gap between the phone back and the back plate (fan air spreads in it)
end_room = 9;      // back plate past the right end for the end cap screws

/* [Fan: 40 x 40 mm, 5 V] */
fan = 40;
fan_hole = 32;     // screw spacing (30 mm fan: 30 / 24)
fan_x = 80;        // fan centre from the left end of the phone
fan_z = 34;        // fan centre from the bottom edge of the phone

/* [Hinge: M5 bolt, washers, nyloc nut] */
tongue_w = 10;     // tongue thickness (x)
tongue_len = 24;   // from the top of the cradle to the hinge axis
tongue_d = 16;     // tongue depth (y)
m5 = 5.4;

/* [Windshield base] */
windshield_view = 62;  // only for the assembled view: glass angle from vertical
base_l = 90;
base_w = 36;
base_t = 4;
ear_t = 5;
ear_h = 20;        // hinge axis height above the glass

$fn = 48;
eps = 0.01;

// derived
in_l = phone_l + 2 * clear;
in_w = phone_w + 2 * clear;
in_t = phone_t + clear;
y_back = in_t + air;                 // inner face of the back plate
x_end = in_l + end_room;             // right end of the back plate

module rounded_box(size, r) {
  hull() for (x = [r, size[0] - r], z = [r, size[2] - r])
    translate([x, 0, z]) rotate([-90, 0, 0]) cylinder(r = r, h = size[1]);
}

// ---------- cradle (phone pocket: x 0..in_l, z 0..in_w, y 0..in_t; y = 0 is the screen side) ----------
module cradle() {
  difference() {
    union() {
      // back plate
      translate([-wall, y_back, -wall]) rounded_box([x_end + wall, back, in_w + 2 * wall], 4);
      // air-gap standoffs: strips along the bottom and top and at the left end
      translate([-wall, in_t, -wall]) cube([x_end + wall, air + eps, wall + 3]);
      translate([-wall, in_t, in_w - 3]) cube([x_end + wall, air + eps, wall + 3]);
      translate([-wall, in_t, -wall]) cube([wall + 3, air + eps, in_w + 2 * wall]);
      // bottom, top and left walls up to the screen side
      translate([-wall, -lip_t(), -wall]) cube([in_l + wall, y_back + lip_t(), wall]);
      translate([-wall, -lip_t(), in_w]) cube([in_l + wall, y_back + lip_t(), wall]);
      translate([-wall, -lip_t(), -wall]) cube([wall, y_back + lip_t(), in_w + 2 * wall]);
      // lip over the screen edge: a frame at the screen side, open at the right end (the end cap closes it)
      translate([0, -lip_t(), 0]) difference() {
        translate([-wall, 0, -wall]) cube([in_l + wall, lip_t(), in_w + 2 * wall]);
        translate([lip, -1, lip]) cube([in_l, lip_t() + 2, in_w - 2 * lip]);
      }
      // hinge tongue on top, centred
      translate([in_l / 2 - tongue_w / 2, y_back + back - tongue_d, in_w]) tongue();
    }
    // phone pocket (open at the right end for sliding the phone in)
    translate([0, 0, 0]) cube([in_l + end_room + 1, in_t, in_w]);
    // camera window through the standoffs and the back plate, widening outwards at cam_fov / 2 from the island so the
    // ultra-wide (123 deg) does not see the edges; open to the top
    hull() {
      translate([cam_x0 - cam_margin, in_t - eps, in_w - cam_top - cam_h - cam_margin])
        cube([cam_len + 2 * cam_margin, eps, cam_h + cam_top + cam_margin + wall + 1]);
      grow = (air + back + 1) * tan(cam_fov / 2);
      translate([cam_x0 - cam_margin - grow, y_back + back + 1, in_w - cam_top - cam_h - cam_margin - grow])
        cube([cam_len + 2 * cam_margin + 2 * grow, eps, cam_h + cam_top + cam_margin + grow + wall + 1]);
    }
    // side buttons: a relief inside the top wall (they are not pressed when the phone shifts up); the wall stays
    translate([btn_x0, 0, in_w - 1]) cube([btn_x1 - btn_x0, in_t, 1 + btn_relief]);
    // fan: air hole and screw holes (M3 self-tapping, 2.6 mm pilot)
    translate([fan_x, y_back - 1, fan_z]) rotate([-90, 0, 0]) cylinder(d = fan - 2, h = back + 2);
    for (dx = [-1, 1], dz = [-1, 1])
      translate([fan_x + dx * fan_hole / 2, y_back - 1, fan_z + dz * fan_hole / 2]) rotate([-90, 0, 0]) cylinder(d = 2.6, h = back + 2);
    // exhaust slots right of the fan and in the bottom wall
    for (i = [0 : 4]) translate([fan_x + fan / 2 + 8 + i * 8, y_back - 1, 14]) cube([4, back + 2, in_w - 28]);
    for (i = [0 : 7]) translate([12 + i * 18, 1.5, -wall - 1]) cube([10, in_t - 3, wall + 2]);
    // end cap screw holes (M3 self-tapping)
    for (z = [in_w * 0.25, in_w * 0.75]) translate([in_l + end_room / 2 + 0.5, y_back - 1, z]) rotate([-90, 0, 0]) cylinder(d = 2.6, h = back + 2);
  }
}

function lip_t() = 1.6;  // lip thickness at the screen

module tongue() {
  difference() {
    hull() {
      cube([tongue_w, tongue_d, 1]);
      translate([0, tongue_d / 2, tongue_len]) rotate([0, 90, 0]) cylinder(d = tongue_d, h = tongue_w);
    }
    translate([-1, tongue_d / 2, tongue_len]) rotate([0, 90, 0]) cylinder(d = m5, h = tongue_w + 2);
  }
}

// ---------- end cap: closes the right end, USB-C / speaker opening, 2x M3 into the back plate ----------
module end_cap() {
  t = 3;
  difference() {
    union() {
      // end wall at x = in_l .. in_l + t, from the screen lip to the back plate
      translate([in_l, -lip_t(), -wall]) cube([t, y_back + lip_t(), in_w + 2 * wall]);
      // lip
      translate([in_l - lip, -lip_t(), -wall]) cube([lip + t, lip_t(), in_w + 2 * wall]);
      // flange on the back plate's outside
      translate([in_l, y_back + back, -wall]) cube([end_room, 3, in_w + 2 * wall]);
      translate([in_l, y_back, -wall]) cube([t, back, in_w + 2 * wall]);
    }
    // USB-C / speaker opening through wall and lip
    translate([in_l - lip - 1, -lip_t() - 1, in_w / 2 - usb_w / 2]) cube([lip + t + 2, in_t + lip_t() + 1, usb_w]);
    for (z = [in_w * 0.25, in_w * 0.75]) translate([in_l + end_room / 2 + 0.5, y_back - 1, z]) rotate([-90, 0, 0]) cylinder(d = 3.4, h = back + 5);
  }
}

// ---------- windshield base: flat plate on the glass (VHB), two ears for the hinge ----------
module base() {
  gap = tongue_w + 0.6;
  difference() {
    union() {
      hull() for (x = [4, base_l - 4], y = [4, base_w - 4]) translate([x, y, 0]) cylinder(r = 4, h = base_t);
      for (x = [base_l / 2 - gap / 2 - ear_t, base_l / 2 + gap / 2])
        translate([x, 0, 0]) hull() {
          translate([0, base_w / 2 - 11, 0]) cube([ear_t, 22, base_t]);
          translate([0, base_w / 2, ear_h]) rotate([0, 90, 0]) cylinder(d = 16, h = ear_t);
        }
    }
    translate([-1, base_w / 2, ear_h]) rotate([0, 90, 0]) cylinder(d = m5, h = base_l + 2);
    // shallow recess for the tape (keeps the glue line even)
    translate([3, 3, -eps]) cube([base_l - 6, base_w - 6, 0.4]);
  }
}

// print orientations
if (part == "cradle") rotate([-90, 0, 0]) translate([0, -(y_back + back), 0]) cradle();  // back plate on the bed
if (part == "cap") rotate([90, 0, 0]) translate([0, lip_t(), 0]) end_cap();  // screen-side face on the bed
if (part == "base") base();
if (part == "all") {
  // assembled, for a look: cradle hanging from the base on the hinge
  color("SteelBlue") cradle();
  color("Orange") end_cap();
  %translate([clear, clear * 0.5, clear]) cube([phone_l, phone_t, phone_w]);  // the phone
  hinge = [in_l / 2, y_back + back - tongue_d / 2, in_w + tongue_len];
  color("Gray") translate(hinge) rotate([-windshield_view, 0, 0]) mirror([0, 0, 1])
    translate([-base_l / 2, -base_w / 2, -ear_h]) base();
}
