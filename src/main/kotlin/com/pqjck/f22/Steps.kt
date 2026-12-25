package com.pqjck.f22

import android.graphics.Color

enum class Sticks { NONE, PAIR, UP_IN, DOWN_IN }
enum class Kind { PLAIN, WIFI, GPS, FLY }
class Light(val name: String, val colors: IntArray, val blinking: Boolean, val words: String)
class Step(val title: String, val short: String, val body: String, val sticks: Sticks = Sticks.NONE,
           val lights: List<Light> = emptyList(), val tip: String? = null, val kind: Kind = Kind.PLAIN)

private val BLUE = Color.rgb(20, 90, 255)
private val RED = Color.rgb(225, 30, 40)
private val WHITE = Color.WHITE

/** From the Contixo F22 manual, reworded. */
val STEPS = listOf(
    Step("Turn on the drone", "Drone on: hold its battery button for 3 seconds", "Set it on flat, level ground. Hold the battery button for 3 seconds.",
        lights = listOf(Light("All lights", intArrayOf(RED), true, "blinking red")),
        tip = "Just testing the app? Take the propellers off first."),
    Step("Turn on the remote", "Remote on, then left stick up and down", "Press power once. Then push the left stick all the way up, then all the way down.",
        Sticks.PAIR, listOf(Light("Rear", intArrayOf(BLUE), true, "flashing blue"), Light("Front", intArrayOf(WHITE), true, "flashing white"))),
    Step("Connect your phone", "Phone connected to the drone", "Close the Contixo app first. Then tap Connect and pick the drone from the list.", kind = Kind.WIFI),
    Step("Calibrate the compass", "Both sticks up and in", "Push both sticks up and inward, toward each other.",
        Sticks.UP_IN, listOf(Light("Rear", intArrayOf(BLUE, RED), true, "blinking blue and red"), Light("Front", intArrayOf(WHITE, RED), true, "blinking white and red")),
        "Not up and outward. That resets the gyro instead."),
    Step("Turn it level", "One full turn, drone level", "Pick the drone up from the back, keep it level, and turn yourself in one full circle.",
        lights = listOf(Light("Rear", intArrayOf(BLUE), false, "solid blue")), tip = "Do this away from cars and metal."),
    Step("Turn it camera down", "One full turn, camera down", "Point the camera at the ground and turn in another full circle.",
        lights = listOf(Light("Front", intArrayOf(WHITE), false, "solid white")),
        tip = "Lights didn't change? Go back two steps and try again."),
    Step("Wait for GPS", "Set it down until every light is solid", "Set it on level ground under open sky and leave it alone. This can take a few minutes.",
        lights = listOf(Light("Rear", intArrayOf(BLUE), false, "solid blue"), Light("Front", intArrayOf(WHITE), false, "solid white")),
        tip = "Fast blinking means it's still searching. It won't find GPS indoors.", kind = Kind.GPS),
    Step("Ready to fly", "Both sticks down and in, then left stick up", "Stand back. Push both sticks down and inward to start the motors, then push the left stick up to take off.",
        Sticks.DOWN_IN, tip = "Or press the remote's takeoff button. It goes up about 5 feet and hovers.", kind = Kind.FLY)
)

class Help(val question: String, val answer: String)

val HELP = listOf(
    Help("The lights keep blinking and it won't take off", "Fast blue and white blinking means it's still looking for GPS.\n\n" +
        "1. Go outside under open sky, away from cars and metal.\n2. Do the compass steps again out there.\n3. Set it down and leave it for 5 minutes.\n\n" +
        "Still blinking? Charge both batteries, then turn everything off and pair the remote again."),
    Help("I want to fly without GPS", "Hold the remote's compass button for 3 seconds. The drone will drift instead of holding its spot, and return home won't work. Stick to a big open area."),
    Help("There's no video", "1. Close the Contixo app. The drone may only talk to one app at a time.\n2. Tap Connect again on the Startup tab.\n3. Turn the drone off and on.\n\nIf it still doesn't work, send the log from the More tab."),
    Help("The video lags or freezes", "Keep a clear line between your phone and the drone, and keep your body out of the way. The drone's WiFi is on the same band as Bluetooth and many home routers, so turn Bluetooth off and move away from the house.\n\nThe camera's WiFi gives out long before the remote does, so losing video doesn't mean you've lost the drone."),
    Help("I lost the video while flying", "Look up at the drone and keep flying with the remote. If you can't see it, press the remote's return button. It climbs first, then flies straight back, so it needs clear air above and on the way."),
    Help("It drifts", "Set the drone on level ground with the motors off. Push both sticks up and outward to reset the gyro. The lights blink fast blue and white while it works.\n\nThen do the compass steps again."),
    Help("The blades spin but it won't lift off", "The battery is low, a blade is bent, or two blades are swapped. A and B blades only work on their own sides."),
    Help("I need to stop the motors now", "Hold the remote's takeoff button for 3 seconds. The motors cut out right away and the drone drops, so only use it in an emergency."),
    Help("How do I get the best video quality?", "Put a microSD card, 32 GB or smaller, in the drone and press the video button on the remote. The card gets 2048 x 1152 video straight from the camera. The app records the 1280 x 720 picture that comes over WiFi.")
)
