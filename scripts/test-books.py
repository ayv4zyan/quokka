#!/usr/bin/env python3
"""Makes the test books that the corpus doesn't have, from books it does: corpus/ -> <out>/.

- locked.epub: The Waste Land locked the way Adobe's DRM locks a book, its text encrypted beside a
  rights file. Quokka explains it can't open it.
- see-through.epub: a page with a picture printed in black on nothing, Georgia's title page from
  the Encyclopaedia Britannica, as scanned pictures often are. Made for a white page, it must not
  vanish on a dark one.

    scripts/test-books.py <out>
"""
import os
import sys
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parent.parent
out = Path(sys.argv[1])
corpus = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(os.environ.get("QUOKKA_CORPUS", root / "corpus"))


def locked():
    with zipfile.ZipFile(corpus / "idpf/wasteland.epub") as book, zipfile.ZipFile(out / "locked.epub", "w") as locked:
        text = next(name for name in book.namelist() if name.endswith(".xhtml") and "nav" not in name)
        for item in book.infolist():
            locked.writestr(item, book.read(item))
        locked.writestr("META-INF/encryption.xml", f"""<?xml version="1.0" encoding="UTF-8"?>
<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
  <enc:EncryptedData>
    <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
    <enc:CipherData><enc:CipherReference URI="{text}"/></enc:CipherData>
  </enc:EncryptedData>
</encryption>
""", zipfile.ZIP_DEFLATED)
        locked.writestr("META-INF/rights.xml", '<adept:rights xmlns:adept="http://ns.adobe.com/adept"/>', zipfile.ZIP_DEFLATED)


def see_through():
    with zipfile.ZipFile(corpus / "idpf/georgia-cfi.epub") as georgia:
        picture = georgia.read("EPUB/images/cover.png")
    paragraph = ("The picture below is printed in black on nothing at all, the way a scan of a printed "
                 "page often is, so that whatever page it is placed on shows through around its type. ") * 3
    files = {
        "META-INF/container.xml": """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="EPUB/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""",
        "EPUB/package.opf": """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:quokka:see-through</dc:identifier>
    <dc:title>A Picture to See Through</dc:title>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2026-12-11T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="page" href="page.xhtml" media-type="application/xhtml+xml"/>
    <item id="picture" href="britannica.png" media-type="image/png"/>
  </manifest>
  <spine><itemref idref="page"/></spine>
</package>""",
        "EPUB/nav.xhtml": """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head>
<body><nav epub:type="toc"><ol><li><a href="page.xhtml">A Picture</a></li></ol></nav></body></html>""",
        "EPUB/page.xhtml": f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>A Picture</title></head>
<body><h1>A Picture</h1><p>{paragraph}</p>
<p><img src="britannica.png" alt="The title page of the Encyclopaedia Britannica, eleventh edition"/></p>
<p>{paragraph}</p></body></html>""",
    }
    with zipfile.ZipFile(out / "see-through.epub", "w") as book:
        book.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", zipfile.ZIP_STORED)
        for name, text in files.items():
            book.writestr(name, text, zipfile.ZIP_DEFLATED)
        book.writestr("EPUB/britannica.png", picture, zipfile.ZIP_STORED)


out.mkdir(parents=True, exist_ok=True)
locked()
see_through()
