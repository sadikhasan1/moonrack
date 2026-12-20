package dev.rackrun.pool

import kotlin.random.Random

/**
 * Names for playing on other devices, online or nearby: a word that describes and a thing, run together,
 * with a number, such as "LuckyComet42". Each player is given one at first and can change it.
 */
object NetNames {
    val FIRST = listOf(
        "Amber", "Ancient", "Arctic", "Astral", "Atomic", "Azure", "Bold", "Bouncy", "Brave", "Breezy",
        "Bright", "Brisk", "Bronze", "Calm", "Candid", "Carbon", "Cheeky", "Chill", "Chrome", "Clever",
        "Cobalt", "Copper", "Cosmic", "Crafty", "Crimson", "Crisp", "Curious", "Daring", "Dapper", "Dusky",
        "Eager", "Electric", "Emerald", "Epic", "Fancy", "Fearless", "Fiery", "Flying", "Frosty", "Fuzzy",
        "Gentle", "Giddy", "Gilded", "Glassy", "Golden", "Grand", "Groovy", "Happy", "Hasty", "Hidden",
        "Humble", "Icy", "Indigo", "Ivory", "Jade", "Jazzy", "Jolly", "Jumpy", "Keen", "Kind",
        "Lazy", "Lively", "Lucky", "Lunar", "Magic", "Mellow", "Merry", "Mighty", "Misty", "Modest",
        "Neon", "Nimble", "Noble", "Odd", "Olive", "Onyx", "Orbital", "Plucky", "Polar", "Proud",
        "Quick", "Quiet", "Quirky", "Rapid", "Rowdy", "Royal", "Ruby", "Rusty", "Sandy", "Scarlet",
        "Secret", "Shady", "Sharp", "Shiny", "Silent", "Silver", "Sleepy", "Slick", "Sly", "Smooth",
        "Snappy", "Snowy", "Solar", "Sonic", "Sparkly", "Speedy", "Spicy", "Steady", "Stellar", "Stormy",
        "Sunny", "Swift", "Tidy", "Tiny", "Topaz", "Tricky", "Turbo", "Velvet", "Violet", "Vivid",
        "Wandering", "Warm", "Wild", "Windy", "Wise", "Witty", "Zany", "Zesty", "Zippy", "Mossy",
    )
    val SECOND = listOf(
        "Albatross", "Anchor", "Arrow", "Badger", "Banjo", "Beacon", "Bear", "Beetle", "Bison", "Bobcat",
        "Breaker", "Buffalo", "Cactus", "Camel", "Canyon", "Captain", "Cheetah", "Comet", "Condor", "Corner",
        "Cougar", "Coyote", "Crane", "Cricket", "Cushion", "Cyclone", "Dingo", "Dolphin", "Dragon", "Eagle",
        "Echo", "Falcon", "Ferret", "Fox", "Gazelle", "Gecko", "Giraffe", "Glacier", "Goblin", "Gopher",
        "Griffin", "Hawk", "Hedgehog", "Heron", "Hippo", "Hornet", "Husky", "Iguana", "Jackal", "Jaguar",
        "Kestrel", "Kiwi", "Koala", "Kraken", "Lantern", "Lemur", "Leopard", "Lizard", "Llama", "Lobster",
        "Lynx", "Magpie", "Mammoth", "Mantis", "Marlin", "Meteor", "Mongoose", "Moose", "Narwhal", "Nebula",
        "Newt", "Octopus", "Orca", "Osprey", "Otter", "Owl", "Panda", "Panther", "Parrot", "Pelican",
        "Penguin", "Pebble", "Phoenix", "Pilot", "Planet", "Pocket", "Puffin", "Puma", "Quasar", "Rabbit",
        "Raccoon", "Raven", "Rhino", "Rocket", "Sailor", "Salmon", "Shark", "Sparrow", "Sphinx", "Spider",
        "Squid", "Stork", "Sunbeam", "Swan", "Thunder", "Tiger", "Toucan", "Turtle", "Viking", "Voyager",
        "Walrus", "Wizard", "Wolf", "Wombat", "Yak", "Yeti", "Zebra", "Nomad", "Hustler", "Rover",
    )

    /** A new name, never longer than [max] letters. */
    fun random(rnd: Random = Random.Default, max: Int = 16): String {
        while (true) {
            val s = FIRST[rnd.nextInt(FIRST.size)] + SECOND[rnd.nextInt(SECOND.size)] + rnd.nextInt(10, 100)
            if (s.length <= max) return s
        }
    }
}
