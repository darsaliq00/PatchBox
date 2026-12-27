/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.domain.manager

/**
 * How the built-in Google Play APK downloader authenticates with Play.
 *
 * [ANONYMOUS] checks in directly without a Google account or token dispenser (supported natively
 * by gplayapi 4.x). [ACCOUNT] uses a signed-in Google account session (preferably a throwaway
 * account) for apps or builds that require an authenticated Play identity.
 */
enum class PlayAuthMode {
    ANONYMOUS,
    ACCOUNT
}
