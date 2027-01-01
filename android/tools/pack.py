import zipfile, struct, sys, os

base, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
libdir = sys.argv[4] if len(sys.argv) > 4 else ''
assetsdir = sys.argv[5] if len(sys.argv) > 5 else ''

src = zipfile.ZipFile(base)
entries = [(i.filename, src.read(i.filename), i.compress_type) for i in src.infolist()]
entries.append(('classes.dex', open(dex, 'rb').read(), zipfile.ZIP_DEFLATED))

if libdir:
    for root, _, files in os.walk(libdir):
        for f in sorted(files):
            p = os.path.join(root, f)
            rel = os.path.relpath(p, libdir).replace(os.sep, '/')
            entries.append(('lib/' + rel, open(p, 'rb').read(), zipfile.ZIP_STORED))

if assetsdir:
    for root, _, files in os.walk(assetsdir):
        for f in sorted(files):
            p = os.path.join(root, f)
            rel = os.path.relpath(p, assetsdir).replace(os.sep, '/')
            entries.append(('assets/' + rel, open(p, 'rb').read(), zipfile.ZIP_DEFLATED))

with zipfile.ZipFile(out, 'w') as z:
    for name, data, ctype in entries:
        info = zipfile.ZipInfo(name, date_time=(2027, 1, 1, 0, 0, 0))
        info.compress_type = ctype
        info.external_attr = 0o644 << 16
        if name.endswith('.so') or name == 'resources.arsc':
            align = 4096 if name.endswith('.so') else 4
            info.compress_type = zipfile.ZIP_STORED
            pos = z.fp.tell()
            base_off = pos + 30 + len(name.encode('utf-8'))
            need = (-(base_off + 4)) % align
            info.extra = struct.pack('<HH', 0xD935, need) + b'\x00' * need
        z.writestr(info, data)

check = zipfile.ZipFile(out)
bad = []
for i in check.infolist():
    if i.filename.endswith('.so') or i.filename == 'resources.arsc':
        off = i.header_offset + 30 + len(i.filename.encode('utf-8')) + len(i.extra)
        align = 4096 if i.filename.endswith('.so') else 4
        if i.compress_type != 0 or off % align != 0:
            bad.append((i.filename, off % align))
print('entries:', len(check.infolist()), 'bad-align:', bad[:5])
