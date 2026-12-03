package com.agentide.feature.git

/**
 * GitHub credentials for git push (v0.25.0, Ko).
 *
 * GitHub has rejected login passwords for git push since 2021, so
 * the credential is a Personal Access Token, stored ONLY in
 * SecureStorage (Keystore) — never in DataStore, never in a
 * project file, never in a remote URL in `.git/config`.
 *
 * Push authenticates through git's own `store` credential helper:
 * `git config --global credential.helper store` plus a
 * `/root/.git-credentials` file (mode 600) in the guest HOME,
 * which lives in app-private storage. The file is written by the
 * guest shell from an environment variable (the runner's
 * sanctioned channel for secrets — never argv, never a shell
 * string), so the token never appears in a command line.
 *
 * Everything in this file is pure string building, so it is
 * unit-testable on the JVM without a runtime.
 */

/** Guest HOME credentials file git's `store` helper reads. */
const val GIT_CREDENTIALS_FILE = "/root/.git-credentials"

/** Env var carrying the credentials line into the guest shell. */
const val GIT_CREDENTIALS_ENV_VAR = "AGENTIDE_GH_CREDENTIALS"

/**
 * Percent-encodes one URL userinfo component (username or
 * token): everything except the RFC 3986 unreserved set
 * (`A-Z a-z 0-9 - _ . ~`). A token may contain `:`, `/`, `@`,
 * `?`, `#` or `%` — unencoded, any of those would break the
 * `https://user:token@github.com` line (or leak the token into
 * the wrong part of the URL). `URLEncoder` is wrong here: it
 * encodes a space as `+`, which userinfo reads literally.
 */
fun encodeUserInfoComponent(value: String): String {
    val out = StringBuilder(value.length)
    for (ch in value) {
        // ASCII-only unreserved set: Char.isLetterOrDigit is
        // true for letters like 'é' too, and those MUST be
        // percent-encoded (UTF-8) in userinfo.
        if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
            ch == '-' || ch == '_' || ch == '.' || ch == '~'
        ) {
            out.append(ch)
        } else {
            for (byte in ch.toString().toByteArray(Charsets.UTF_8)) {
                out.append('%')
                out.append("%02X".format(byte))
            }
        }
    }
    return out.toString()
}

/** The one line git's `store` helper matches for github.com. */
fun buildGitCredentialsLine(username: String, token: String): String =
    "https://${encodeUserInfoComponent(username)}:${encodeUserInfoComponent(token)}@github.com"

/**
 * Guest shell script that writes the credentials file from
 * [GIT_CREDENTIALS_ENV_VAR]. The format is `%s` with the value
 * as an argument, so a `%` in the token cannot be re-parsed.
 */
fun gitCredentialsWriteScript(): String =
    "printf '%s\\n' \"\$$GIT_CREDENTIALS_ENV_VAR\" > $GIT_CREDENTIALS_FILE && chmod 600 $GIT_CREDENTIALS_FILE"
