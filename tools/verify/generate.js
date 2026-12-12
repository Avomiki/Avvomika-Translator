// Generates large test mods with S4TK (independent implementation) — used to test AVVOMIKA's reader.
const { Package, StringTableResource, RawResource } = require('@s4tk/models');
const { BinaryResourceType } = require('@s4tk/models/enums');
const fs = require('fs');
const out = process.argv[2];

function fnv32(s) { let h = 0x811c9dc5n; for (const b of Buffer.from(s.toLowerCase(), 'utf8')) { h = (h * 0x1000193n) & 0xffffffffn; h ^= BigInt(b); } return Number(h); }

const samples = [
  (i) => `Chat with {0.SimFirstName} about hobby #${i}`,
  (i) => `{0.SimFirstName} feels inspired after talking to {1.SimFullName}. {M0.He}{F0.She} wants to paint.`,
  (i) => `<b>Warning:</b> this action costs {0.Money} §${i}`,
  (i) => `Line one ${i}\\nLine two\\nLine three`,
  (i) => `Ask {M1.him}{F1.her} on a date (${i})`,
  (i) => `Total: {0.Number} items, {1.String}`,
  (i) => `<i>Mood:</i> {0.SimFirstName} is <font color="#FF0000">Angry</font>`,
  (i) => `Unicode test ${i}: café — naïve “quotes” 😀 日本語`,
  (i) => `Simple interaction ${i % 50}`,           // duplicates of source text
];

function table(lang, base, count, seed, variant) {
  const entries = [];
  for (let i = 0; i < count; i++) {
    let v = samples[(i + seed) % samples.length](i);
    if (variant === 'v2' && i % 97 === 0) v = v + ' (updated)';
    entries.push({ key: fnv32(`avvomika_test_${base}_${i}`), value: v });
  }
  if (variant === 'v2') for (let i = 0; i < 40; i++) entries.push({ key: fnv32(`avvomika_new_${base}_${i}`), value: `New string ${i} for {0.SimFirstName}` });
  const s = new StringTableResource();
  for (const e of entries) {
    if (variant === 'v2' && e.key % 53 === 0) continue; // removed strings
    s.add(e.key, e.value);
  }
  return s;
}

function key(lang, base, group) { return { type: BinaryResourceType.StringTable, group, instance: (BigInt(lang) << 56n) | BigInt(base) }; }

for (const variant of ['v1', 'v2']) {
  const pkg = new Package();
  const bases = [0x00A1B2C3D4E5F6n, 0x0011223344556677n & 0x00FFFFFFFFFFFFFFn, 0x00DEADBEEF0001n];
  const sizes = [3000, 1500, 600];
  bases.forEach((b, t) => {
    pkg.add(key(0x00, b, 0x80000000), table(0, b, sizes[t], t, variant));
    // other languages copy English (typical for mods)
    pkg.add(key(0x08, b, 0x80000000), table(0, b, sizes[t], t, variant));
  });
  // existing partial Russian translation for the 3rd table
  const ru = new StringTableResource();
  const en3 = table(0, bases[2], sizes[2], 2, 'v1');
  en3.entries.forEach((e, i) => { if (i < 200) ru.add(e.key, i % 2 === 0 ? `Русский перевод ${i}: {0.SimFirstName} — «тест»` : e.value); });
  pkg.add(key(0x12, bases[2], 0x80000000), ru);
  // a long string
  const long = new StringTableResource(); long.add(fnv32('long'), 'Long text '.repeat(600)); pkg.add(key(0x00, 0x00000000BADF00Dn, 0), long);
  // XML tuning with literal text (for diagnostics)
  const xml = `<?xml version="1.0" encoding="utf-8"?>\n<I c="Trait" i="trait" m="traits.traits" n="avvomika_test_trait" s="123456"><T n="display_name">Literal English Name</T><T n="trait_description">0x1234ABCD</T></I>`;
  pkg.add({ type: 0xCB5FDDC7, group: 0, instance: 123456n }, RawResource.from(Buffer.from(xml, 'utf8')));
  fs.writeFileSync(`${out}/BigTestMod_${variant}.package`, pkg.getBuffer());
  console.log(variant, pkg.size, 'resources');
}
