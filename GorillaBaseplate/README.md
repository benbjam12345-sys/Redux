# Gorilla Movement Lab — minimal Quest movement test

A standalone immersive OpenXR APK for Meta Quest 3S.

## Current build
- One large solid white baseplate and a dark empty background.
- Exactly two visible white dots attached to the tracked left and right controllers.
- No arms, grid, text, props, menus, cosmetics, or networking.
- OpenXR Stage reference space so y=0 aligns with the play-area floor; the XR origin is held at floor level.
- Arm-push movement when a tracked hand is near the floor and swept opposite to the desired travel direction.
- Left thumbstick smooth walking as a backup while arm-push contact is tuned.

No PlayFab or online service is needed for local movement. The APK still needs in-headset testing to tune the hand contact threshold to the Quest 3S runtime.


## Install-fix build (v0.2.0)

This APK uses a separate Android package ID (`com.benzayden.gorillabaseplate.installfix`) so it can install alongside a prior test APK whose debug signing key differs. It keeps the black baseplate, Quest OpenXR grip-pose map, hand-push locomotion prototype, and blue sky/clouds.
