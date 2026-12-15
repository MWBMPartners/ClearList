package com.mwbm.clearlist.core.common

/**
 * An error whose message is written for people (iOS `LocalizedError` with an `errorDescription`): `ErrorText` shows it as
 * it is, and any other failure (a dropped connection, a parser's or the system's text) as a plain sentence. A marker, not
 * the class's package, because R8 renames the app's classes in the release build.
 */
public interface LocalizedError
