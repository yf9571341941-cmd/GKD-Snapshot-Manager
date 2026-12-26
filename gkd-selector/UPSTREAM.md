# Upstream selector engine

This directory contains the official GKD selector engine Kotlin sources from:

- Repository: https://github.com/gkd-kit/gkd
- Upstream path: `gkd-selector/`
- Pinned upstream commit: `301e7e0a2aeb6ede954dcb93dbf53e56ae45a57d`
- Upstream package version at this commit: `@gkd-kit/selector 0.6.1`
- License: `GPL-3.0-only`

The Kotlin commonMain and jvmMain source sets are vendored so the Android application can execute the same selector parser and matcher locally. Changes made in this copy must be documented and kept distinguishable from upstream source changes. Preserve the upstream copyright and license notices.

The upstream JavaScript distribution is not used by this Android app. This module builds only the JVM target, which is the target consumed by the Android application.

## Local compatibility changes

The vendored upstream source is kept pinned to the commit above. To preserve compatibility with this application's existing Kotlin 2.0.21 toolchain, three source-only compatibility edits are applied and documented here:

- Expression-bodied evaluator functions containing non-local returns were converted to block bodies; evaluation branches and return values are unchanged.
- The experimental explicit backing-field property was expressed using a private mutable list and a read-only getter.
- `continue`/`break` statements inside inline lambda bodies were rewritten as explicit control-flow blocks.

No selector grammar, parser semantics, type model, matching algorithm, or public engine API was intentionally changed by these compatibility edits.
