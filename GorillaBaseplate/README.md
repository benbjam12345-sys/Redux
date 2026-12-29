# Gorilla Movement Lab — Quest VR game prototype

This is a standalone immersive VR game APK for Meta Quest 3S, not a utility/launcher app. It should boot directly into the 3D practice scene through the OpenXR immersive-headset activity.

## Prototype features
- A flat practice baseplate with grid lines and marked edges.
- Tracked controller hands and simple arm visuals.
- First-pass arm-push locomotion.
- OpenXR Android loader and immersive HMD launch intent are verified in the build workflow.

This is still a very early movement prototype: it has no Gorilla Tag assets, online multiplayer, cosmetics, menus, or PlayFab. PlayFab is for online services and is not needed for local movement.

## Build
The workflow downloads Godot 4.6.3 and Android export templates, installs the Android build template into the project, exports a signed arm64 Android APK, and verifies that the OpenXR loader and immersive-headset manifest metadata are inside the APK. The package is debug-signed and intended for sideload testing. It has not been physically tested on a Quest headset.

## Testing
The game should launch into VR immediately. Put a controller hand close to the floor and push/sweep it to test the initial arm-push locomotion. The current contact tuning is a first pass and will need headset testing.
