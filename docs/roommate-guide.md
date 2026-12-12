# Home dashboard: quick guide

The tablet on the stand controls the lights and the robot vacuum. You don't need to set anything up.
Just tap.

## Lights
- Tabs along the top of the Lights section: **Living room**, **Bar**, and **All**.
- Each tab has a big on/off switch and a brightness slider for the whole group. Each light below it has its own.
- The coloured dots under a light change its colour.

## Scenes (one tap, many lights)
The buttons under the clock: **Golden hour**, **Movie night**, **Bright**, **Leaving home** (turns everything off).
**+ New scene** makes your own: it starts from the lights as they are now, so set them the way you like,
then name it and save. **Edit scenes** changes or deletes them.

## Routines (automatic)
**Routines** (top right) runs a scene by itself at a time you pick, on the days you pick. Switch one off
with its toggle, or delete it. They keep running even if the tablet is off.

## Vacuum
- **Start cleaning** cleans everything, **Dock** sends it home, **Find** makes it beep.
- **Rooms & modes** lets you pick rooms, suction and mopping.
- Leave it docked when you're not using it so it stays charged.

## Music
The Music card shows what's playing and has play, pause and skip. **Open Apple Music** opens the app.

## Dock mode
After a few minutes of no touching, the screen shows a big clock. Touch it to come back.

## From a laptop (if the tablet is off)
Anyone on the home Wi-Fi can use the `aria` command. See `cli/README.md` for setup. Then:

```
aria lights off            all lights off
aria lights on bar         bar lights on
aria lights mode           pick a scene from a list
aria lights --1 40         light number 1 to 40%
aria vac full              vacuum everything
aria vac dock              send the vacuum home
aria mop kitchen           vacuum and mop the kitchen (it only mops the kitchen)
aria map                   a sketch of the home with the lights numbered
```

## If something is wrong
- **Tablet says it isn't connected:** check the small Raspberry Pi box is plugged in, wait two minutes,
  then check the Wi-Fi. Unplugging it and plugging it back in is safe.
- **One light doesn't respond:** check it has power. If it still doesn't, tell the owner.
- **The vacuum shows offline or won't start:** check it is on its dock and charged. If it's still offline
  after a few minutes, tell the owner.
- Please don't change the Pi Address in **Settings** or unplug the router. Everything else is safe to try.
