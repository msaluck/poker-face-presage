package com.msaluck.pokerface

object Prompts {

    /** Neutral, truthful warm-up tasks used to record each player's calm baseline. */
    val CALIBRATION = listOf(
        "Say your name, then slowly count from 1 to 10.",
        "Describe what you can see around you right now.",
        "Tell us what you had for breakfast today.",
    )

    /**
     * Open prompts that work both ways: on TRUTH you answer honestly,
     * on BLUFF you invent a convincing story. Kept light and party-safe.
     */
    val ANSWER = listOf(
        "Describe the last thing you cooked.",
        "Tell us about the strangest food you have ever eaten.",
        "What was your favourite toy as a child, and why?",
        "Describe the best holiday you have been on.",
        "Tell us about a time you got lost.",
        "What is the most useless skill you have?",
        "Describe the last movie you watched in a cinema.",
        "Tell us about your first phone.",
        "What is a song you secretly know all the words to?",
        "Describe the worst haircut you ever had.",
        "Tell us about the most famous person you have seen in real life.",
        "What did you want to be when you grew up?",
        "Describe the last gift you gave someone.",
        "Tell us about an animal that scared you.",
        "What is the most expensive thing you have broken?",
        "Describe your best friend in primary school.",
        "Tell us about a time you laughed at the wrong moment.",
        "What is the weirdest thing in your bag right now?",
        "Describe a competition you once won.",
        "Tell us about the last time you sang in public.",
        "What is a food you refuse to eat, and why?",
        "Describe the best birthday you have had.",
        "Tell us about a time you fell asleep somewhere odd.",
        "What is a hobby you tried and quit?",
        "Describe the oldest thing you own.",
        "Tell us about a time you were late for something important.",
        "What is the most embarrassing nickname you have had?",
        "Describe a talent nobody here knows you have.",
        "Tell us about your worst cooking disaster.",
        "What is a rule you broke at school?",
        "Describe a dream you remember well.",
        "Tell us about the longest trip you have taken by road.",
        "What is a superstition you follow?",
        "Describe the first concert or live show you went to.",
        "Tell us about a time you won or lost money on a bet.",
        "What is something you collect?",
        "Describe your most-used app and why.",
        "Tell us about a time you met someone by pure coincidence.",
        "What sport were you surprisingly good at?",
        "Describe the best meal you have ever had.",
    )
}
