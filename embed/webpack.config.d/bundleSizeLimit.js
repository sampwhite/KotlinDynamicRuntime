// Webpack's own size warning is off: its default is 244 KiB before compression, and the script was 365 KB with only
// parsing, validation, and one call in it. The size of `embed.js` is held by `embedSizeCheck` (embed/build.gradle.kts),
// which fails the build when the script, gzipped, is over its budget.
// Kotlin/JS merges every file in webpack.config.d into the generated config.
config.performance = Object.assign(config.performance || {}, { hints: false });
