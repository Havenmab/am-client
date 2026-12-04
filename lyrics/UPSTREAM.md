# Upstream

`lyrics/` comes from <https://github.com/Zennmn/LyricKt>, branch `main`, commit `6c29f4f674d460f3b5486a25190a9a23398eeaed` (2026-12-04).

## Local modifications

Only `build.gradle.kts`, so the module builds inside this project's AGP 9 toolchain:

- removed the `org.jetbrains.kotlin.android` plugin (AGP 9 has built-in Kotlin support);
- `compileSdk` 35 → 37;
- removed the `kotlinOptions { jvmTarget = "17" }` block;
- `androidx.recyclerview:recyclerview` 1.3.2 → 1.4.0.

No file under `src/` is modified. `LICENSE` is a copy of the upstream root license (the upstream `lyrics/` directory has none).

## Updating

1. Clone the upstream repo and check out the wanted commit.
2. Replace `lyrics/src/` and `lyrics/README*.md` with the upstream ones.
3. Re-apply the `build.gradle.kts` changes above and update the commit hash here.
