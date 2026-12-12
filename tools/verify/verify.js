// Independent verification of packages written by AVVOMIKA: reads them with S4TK and dumps every STBL as JSON.
const { Package, StringTableResource } = require('@s4tk/models');
const fs = require('fs');
const file = process.argv[2];
const pkg = Package.from(fs.readFileSync(file), { decompressBuffers: true });
const tables = [];
for (const entry of pkg.entries) {
  const k = entry.key;
  const res = { type: k.type.toString(16).padStart(8, '0'), group: k.group.toString(16).padStart(8, '0'), instance: k.instance.toString(16).padStart(16, '0') };
  if (k.type === 0x220557DA) {
    const stbl = StringTableResource.from(entry.value.getBuffer ? entry.value.getBuffer() : entry.value.buffer);
    res.strings = stbl.entries.map(e => ({ key: e.key.toString(16).padStart(8, '0'), value: e.value }));
  }
  tables.push(res);
}
console.log(JSON.stringify({ resources: tables.length, tables }, null, 0));
