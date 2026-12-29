# Gorilla Baseplate Movement — Quest prototype

This is the first small standalone VR prototype for Meta Quest 3S. It is not the finished fan game.

## Current prototype
- OpenXR Quest APK export target.
- A single flat practice baseplate with grid and edge markers.
- Visible controller hand markers and simple arm visuals.
- Experimental arm-push locomotion: when a tracked hand is near the floor, moving it backward moves the player origin the opposite way. Releasing the hands preserves a little momentum, then gravity and drag slow the player.
- No Gorilla Tag assets, no online multiplayer, no cosmetics, no menus, and no PlayFab connection yet.

## Build
The GitHub Actions workflow in `.github/workflows/build-gorilla-baseplate.yml` downloads Godot 4.6.3 and Android export templates, exports an arm64 Quest APK, and uploads it as a workflow artifact. The APK will need to be tested on a Quest headset; the movement/contact tuning is only a first pass.

## Test controls
Put one or both controller hands near the floor and push back/down to move. Keep a hand planted and sweep it to move across the plate. Release to coast. The current contact check only targets the flat floor; wall pushes and more advanced collision handling can be added later.
