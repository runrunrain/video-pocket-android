const assert = require("node:assert/strict");
const fs = require("node:fs");
const source = fs.readFileSync("app/src/main/java/com/dot/videopocket/MainActivity.java", "utf8");
const declaration = source.split("String EPISODE_SCRIPT=")[1].split("private Button webEpisode")[0];
const script = [...declaration.matchAll(/"([^"]*)"/g)].map(m => m[1]).join("");
let controls = [], clicked = [];
const document = {querySelectorAll: () => controls};
const getComputedStyle = e => ({visibility: e.hidden ? "hidden" : "visible"});
const jump = eval(script);
function button(innerText, extra = {}) {
    return {innerText, getClientRects: () => [{}], getAttribute: () => null,
        click: () => clicked.push(innerText), ...extra};
}
controls = [button("下一页"), button("上一集", {disabled: true}),
    button("下一集", {hidden: true}), button("下集", {getClientRects: () => []}),
    button("上集", {getAttribute: key => key === "aria-disabled" ? "true" : null})];
assert.equal(jump(-1), false);
assert.equal(jump(0), false);
assert.equal(jump(1), false);
controls.push(button(" 上一集 "), button("▶", {title: "Next Episode"}));
assert.equal(jump(-1), true);
assert.deepEqual(clicked, []);
assert.equal(jump(0), true);
assert.equal(jump(1), true);
assert.deepEqual(clicked, [" 上一集 ", "▶"]);
console.log("Episode controls passed");
