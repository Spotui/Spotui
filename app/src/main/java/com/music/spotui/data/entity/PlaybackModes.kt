package com.music.spotui.data.entity

/**
 * Three-mode repeat matching official Spotify:
 * - OFF: Plays until the end of the queue or transitions to autoplay.
 * - ALL: Loops the entire queue/playlist continuously.
 * - ONE: Repeats the currently playing track indefinitely.
 */
enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

/**
 * Three-mode shuffle matching official Spotify:
 * - OFF: Sequential playback in original playlist/album order.
 * - SHUFFLE: Randomly shuffles the current queue.
 * - SMART: Spotify Smart / Magic Shuffle; shuffles the queue and injects contextual
 *   recommendation tracks every 3-4 songs fitting the queue's genre and mood.
 */
enum class ShuffleMode {
    OFF,
    SHUFFLE,
    SMART,
}

