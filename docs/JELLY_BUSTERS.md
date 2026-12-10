# Jelly Busters Smart Play

This implementation targets the Android game [Jelly Busters by Moon Active](https://play.google.com/store/apps/details?id=com.moonactive.jellybusters). Other apps with similar names are outside the package guard.

## Start a session

Install the debug APK from the feature/jelly-busters workflow. Its launcher and accessibility service are both named **GhostHand Jelly Test**. It uses a separate Android application ID. Enable its accessibility service, tap **Smart Play**, and approve Android's screen capture prompt. GhostHand opens the installed game. Keep the phone unlocked and in portrait on the same Fold display. The floating pause and stop controls remain available. The game must be installed separately.

## What the agent watches

The [gameplay guide](https://jellybusters.org/guides/how-to-play/) and [Apple's gameplay feature](https://apps.apple.com/jm/iphone/story/id6803040003) describe the conveyor, the exposed blocks, the front of each queue, and the five waiting slots. The [game FAQ](https://jellybusters.org/faq/) describes the ordinary win reward and the optional ad multiplier.

The reader locates the rail and waiting pads, samples the outermost cubes from four directions, and looks for numbered pieces at the front and in the waiting area. It estimates visible colours and prefers useful parked pieces when space is tight. The next piece in a queue can inform a choice but cannot be tapped directly. Linked pieces use an extra waiting-space allowance. Prices, hidden colours and boosters are never chosen as puzzle targets.

The controller checks a proposed tap on two captures, allows time for the lap, and limits repeats on the same board. It looks for free claim, next, play and retry controls. In-game ads can be dismissed when a skip label or recognizable close mark appears. Other foreground packages suspend the player. It does not tap store install buttons, purchase lives, buy a continue, accept agreements, or select the reward multiplier.

## Verification and limits

The unit tests exercise board recognition, move selection, queue lookahead, timing, duplicate suppression, menus, paid offers and ad close controls. During development the reader was also replayed against six store images and six cropped stage thumbnails. These stills check geometry. They cannot verify Android gesture delivery, full level completion or a specific ad SDK. The policy is a heuristic and can lose. An unfamiliar tutorial, dimmed overlay, changed artwork, an ad without a visible close, exhausted lives, or screen capture ending can interrupt a session. No automatic purchase or blind corner tap is used to get past these states.

## Build

CI runs `gradle testDebugUnitTest assembleDebug` and uploads the debug APK. Use `-PjellyTest=true` for a local build with the same side-by-side application ID. The Woodoku and Water Sort players use their existing logic.
