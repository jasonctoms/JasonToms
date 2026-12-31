// Works around a WebKit bug that leaves the site blank in every browser on iOS 27.2, and in Safari
// 27.2 on macOS: https://bugs.webkit.org/show_bug.cgi?id=329421
//
// Compose draws by calling Skia through one small wrapper per function in skiko.mjs. The wrappers end
// in a tail call, and once WebKit has optimized one, the numbers 0 and 1 can reach Skia as NaN. Making
// the call inside try/finally means it is no longer a tail call:
//
//   before: export let f = (...a) => (f = loadedWasm._["f"])(...a)
//   after:  export let f = (...a) => { try { return loadedWasm._["f"](...a) } finally {} }
//
// Delete this file once Skiko ships the same fix (https://github.com/JetBrains/skiko/pull/1371) or
// iOS 27.2 no longer matters. The build fails if the wrappers stop looking like this, so a Skiko
// update can't quietly bring the blank page back.
(function (config) {
    const { NormalModule } = require("webpack");
    const name = "SkikoTailCalls";
    const wrapper = /^export let (\w+) = \(\.\.\.a\) => \(\1 = loadedWasm\._\["\1"\]\)\(\.\.\.a\);?$/gm;

    function rewrite(source) {
        let count = 0;
        const rewritten = source.replace(wrapper, (_, fn) => {
            count++;
            return `export let ${fn} = (...a) => { try { return loadedWasm._["${fn}"](...a) } finally {} }`;
        });
        const expected = (source.match(/^export let /gm) || []).length;
        if (count === 0 || count !== expected) {
            throw new Error(
                `${name}: rewrote ${count} of ${expected} wrappers in skiko.mjs. Skiko has probably changed ` +
                "how it generates them, see composeApp/webpack.config.d/skikoTailCalls.js"
            );
        }
        return rewritten;
    }

    config.plugins.push({
        apply(compiler) {
            compiler.hooks.compilation.tap(name, (compilation) => {
                NormalModule.getCompilationHooks(compilation).processResult.tap(name, (result, module) => {
                    if (!/[\\/]skiko\.mjs$/.test(module.resource || "")) return result;
                    const [source, ...rest] = result;
                    return [rewrite(source.toString()), ...rest];
                });
            });
        },
    });
})(config);
