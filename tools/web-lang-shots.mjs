// Renders the website in several languages with the language menu open, right to left included,
// and checks that nothing is wider than the screen and every language has its text.
//   node tools/web-lang-shots.mjs http://localhost:8000/ web-check
import puppeteer from "puppeteer-core";

const [base, out] = process.argv.slice(2);
const browser = await puppeteer.launch({
  executablePath: process.env.CHROME, headless: true, args: ["--no-sandbox"]
});
const cases = [
  ["fr", 412, 900, true], ["de", 412, 900, false], ["ja", 412, 900, false], ["ar", 412, 900, true],
  ["ar", 1366, 900, true], ["uk", 320, 700, true], ["ko", 844, 390, true], ["pl", 1366, 900, false],
  ["tr", 412, 900, false], ["it", 412, 900, false], ["es", 1366, 900, true]
];
let failed = 0;
for (const [lang, w, h, open] of cases) {
  const page = await browser.newPage();
  await page.setViewport({ width: w, height: h, deviceScaleFactor: 1 });
  await page.goto(`${base}?lang=${lang}`, { waitUntil: "networkidle0" });
  await new Promise((r) => setTimeout(r, 400));
  if (open) {
    await page.click("#langBtn");
    await new Promise((r) => setTimeout(r, 300));
  }
  const info = await page.evaluate(() => {
    const m = document.getElementById("langMenu").getBoundingClientRect();
    return {
      lang: document.documentElement.lang, dir: document.documentElement.dir,
      title: document.querySelector("h1").textContent.trim(),
      scrollW: document.documentElement.scrollWidth, innerW: innerWidth,
      menu: [Math.round(m.left), Math.round(m.right), Math.round(m.top), Math.round(m.bottom)],
      items: [...document.querySelectorAll("#langMenu [data-lang]")].map((b) => b.getBoundingClientRect().height)
    };
  });
  const problems = [];
  if (info.scrollW > info.innerW) problems.push(`wider than the screen: ${info.scrollW} > ${info.innerW}`);
  if (open && (info.menu[0] < 0 || info.menu[1] > info.innerW)) problems.push(`menu outside the screen: ${info.menu}`);
  if (open && info.items.some((x) => x < 44)) problems.push("menu rows under 44 px");
  if (lang === "ar" && info.dir !== "rtl") problems.push("Arabic is not right to left");
  if (lang !== "es" && /Tus archivos/.test(info.title)) problems.push("still in Spanish");
  console.log(`${lang} ${w}x${h} lang=${info.lang} dir=${info.dir} menu=${info.menu} h1="${info.title}" ${problems.join("; ") || "ok"}`);
  if (problems.length) failed++;
  await page.screenshot({ path: `${out}/lang_${lang}_${w}${open ? "_menu" : ""}.png` });
  if (!open) await page.screenshot({ path: `${out}/lang_${lang}_${w}_full.png`, fullPage: true });
  await page.close();
}
await browser.close();
process.exit(failed ? 1 : 0);
