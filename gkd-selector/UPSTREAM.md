# Upstream selector engine

This directory contains the official GKD selector engine Kotlin sources from:

- Repository: https://github.com/gkd-kit/gkd
- Upstream path: `gkd-selector/`
- Pinned upstream commit: `301e7e0a2aeb6ede954dcb93dbf53e56ae45a57d`
- Upstream package version at this commit: `@gkd-kit/selector 0.6.1`
- License: `GPL-3.0-only`

The Kotlin commonMain and jvmMain source sets are vendored so the Android application can execute the same selector parser and matcher locally. Changes made in this copy must be documented and kept distinguishable from upstream source changes. Preserve the upstream copyright and license notices.

The upstream JavaScript distribution is not used by this Android app. This module builds only the JVM target, which is the target consumed by the Android application.
