// Aria dock: a wedge-shaped stand for the Galaxy Tab S9 FE+ with a hollow base for a Raspberry Pi 4B.
// All dimensions in mm. Open in OpenSCAD (free): F5 preview, F6 render, F7 export STL.
//
// Low voltage only. No mains wiring, sockets or plugs belong in this box. The wall charger stays
// plugged into the wall and a USB-C cable comes in through the open back.
// NOT print-tested yet. Check the numbers marked CHECK against your own tablet and cover first.

$fn = 48;

part    = "all";   // "all", "left" or "right": split in two halves if your print bed is too small
buttons = false;   // true cuts the Cherry MX switch holes in the front face (wire them to the Pi later)
key_n     = 8;     // number of keys
key_pitch = 19.05; // standard 1u key spacing
key_hole  = 14;    // MX plate cutout, 14 x 14 square
key_plate = 1.5;   // plate thickness the switch clips need; the rest of the wall is recessed from inside
port_right = true; // CHECK which side of the tablet its USB-C port is on when it sits in landscape

// Tablet
tab_w = 285;       // CHECK: long side, measure with the cover on
tab_h = 185;       // CHECK: short side, measure with the cover on
angle = 60;        // tablet angle from the table, degrees
front_h = 45;      // height of the front face

// Structure
wall   = 3;
lip_t  = 3;        // thickness of the lip the tablet's bottom edge rests on
lip_h  = 10;       // how far the lip sticks out of the slope
rail_t = 3;
rail_h = 8;        // side rails that keep the tablet centred
clear  = 1.5;      // gap between tablet and rails
bay    = 28;       // extra space beside the tablet where the cable comes out to reach its port
port_s = tab_h / 2; // how far up the slope the port sits (middle of the short edge)

// Derived
L  = tab_h + lip_t;                          // length of the slope surface
D  = L * cos(angle);                         // depth of the base
Hb = front_h + L * sin(angle);               // height at the back
W  = rail_t + clear + tab_w + clear + bay + rail_t;

// A point s along the slope and h out of it, as [y, z]
function P(s, h) = [s * cos(angle) - h * sin(angle),
                    front_h + s * sin(angle) + h * cos(angle)];

module across(x0, x1) {        // extrude a 2D [y,z] shape along X from x0 to x1
    translate([x0, 0, 0]) rotate([90, 0, 90]) linear_extrude(x1 - x0) children();
}

module profile() { polygon([[0, 0], [D, 0], [D, Hb], [0, front_h]]); }

module shell() {
    difference() {
        across(0, W) profile();
        across(wall, W - wall) offset(delta = -wall) profile();
        // open back so the Pi and cables go in from behind
        translate([wall, D - wall - 0.1, wall])
            cube([W - 2 * wall, wall + 0.2, Hb - 12 - wall]);
        // vent slots in the floor
        for (i = [0 : 7])
            translate([wall + 25 + i * 30, 15, -0.1]) cube([14, 55, wall + 0.2]);
        // cable slot through the slope, in the bay beside the tablet
        translate([W - rail_t - bay / 2 - 7, 0, front_h]) rotate([angle, 0, 0])
            translate([0, lip_t + port_s - 8, -3 * wall]) cube([14, 16, 6 * wall]);
        if (buttons)
            for (i = [0 : key_n - 1]) {
                kx = W / 2 + (i - (key_n - 1) / 2) * key_pitch;   // centred along the front
                // square hole for the switch body
                translate([kx - key_hole / 2, -0.1, front_h / 2 - key_hole / 2])
                    cube([key_hole, wall + 0.2, key_hole]);
                // recess from inside so only key_plate mm of wall is left for the clips to grip
                translate([kx - 8.25, key_plate, front_h / 2 - 8.25])
                    cube([16.5, wall, 16.5]);
            }
    }
    // lip along the bottom edge of the slope
    across(0, W) polygon([P(0, 0), P(lip_t, 0), P(lip_t, lip_h), P(0, lip_h)]);
    // side rails
    across(0, rail_t)       polygon([P(0, 0), P(L, 0), P(L, rail_h), P(0, rail_h)]);
    across(W - rail_t, W)   polygon([P(0, 0), P(L, 0), P(L, rail_h), P(0, rail_h)]);
    // Raspberry Pi 4B standoffs (mounting holes 58 x 49, board 85 x 56)
    pi_x = wall + 12; pi_y = 12;
    for (dx = [3.5, 3.5 + 58], dy = [3.5, 3.5 + 49])
        translate([pi_x + dx, pi_y + dy, wall - 0.1])
            difference() {
                cylinder(d = 6.5, h = 6.1);
                translate([0, 0, 1]) cylinder(d = 2.2, h = 6);
            }
}

module dock() {
    if (port_right) shell();
    else translate([W, 0, 0]) mirror([1, 0, 0]) shell();
}

if (part == "left")       intersection() { dock(); translate([-1, -50, -1]) cube([W / 2 + 1, D + 100, Hb + 100]); }
else if (part == "right") intersection() { dock(); translate([W / 2, -50, -1]) cube([W, D + 100, Hb + 100]); }
else dock();
