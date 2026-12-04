package com.anchor.testing

/**
 * JUnit categories for the test levels; see testLevel in app/build.gradle.kts.
 * A test class with neither is a unit test.
 */

/** One screen, activity, service or receiver, under Robolectric, its collaborators faked. */
interface ComponentTest

/** Real pieces working together: the Hilt graph, Room, DataStore, HTTP to a local server. */
interface IntegrationTest
