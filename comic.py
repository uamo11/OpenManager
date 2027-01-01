# A comic of 60 pages, 30 MB or more, as the programs that convert them make it: a page is an SVG with a picture.
import io, os, sys, zipfile
from PIL import Image, ImageDraw, ImageFont
N = 60
z = zipfile.ZipFile(sys.argv[1], 'w')
z.writestr('mimetype', 'application/epub+zip')
z.writestr('META-INF/container.xml', '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
m = s = ''
for i in range(1, N + 1):
    im = Image.blend(Image.frombytes('RGB', (1000, 1500), os.urandom(4500000)), Image.new('RGB', (1000, 1500), ((i * 47) % 256, (i * 91) % 256, (i * 23) % 256)), .6)
    d = ImageDraw.Draw(im); d.rectangle((250, 500, 750, 900), fill='white'); d.text((330, 560), str(i), fill='black', font=ImageFont.load_default(260))
    b = io.BytesIO(); im.save(b, 'JPEG', quality=85); z.writestr('OEBPS/images/page %d.jpg' % i, b.getvalue())
    z.writestr('OEBPS/text/p%d.xhtml' % i, '<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>%d</title></head><body><div style="position:absolute;width:1000px;height:1500px"><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100%%" height="100%%" viewBox="0 0 1000 1500"><image width="1000" height="1500" xlink:href="../images/page%%20%d.jpg"/></svg></div></body></html>' % (i, i))
    m += '<item id="p%d" href="text/p%d.xhtml" media-type="application/xhtml+xml"/><item id="i%d" href="images/page%%20%d.jpg" media-type="image/jpeg"/>' % (i, i, i, i); s += '<itemref idref="p%d"/>' % i
z.writestr('OEBPS/content.opf', '<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Test comic</dc:title></metadata><manifest>%s</manifest><spine>%s</spine></package>' % (m, s)); z.close()
