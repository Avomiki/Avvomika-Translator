"""Reads a package with the parser of the original Sims 4 Translator 1.4 (voky1, MIT) and prints all STBLs as JSON."""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from packer.dbpf import DbpfPackage
from packer.stbl import Stbl

out = []
with DbpfPackage.read(sys.argv[1]) as pkg:
    for rid in pkg.search_stbl():
        s = Stbl(rid, pkg[rid].content)
        out.append({"group": "%08x" % rid.group, "instance": "%016x" % rid.instance,
                    "strings": [{"key": "%08x" % k, "value": v} for k, v in s.strings.items()]})
print(json.dumps({"tables": out}, ensure_ascii=False))
