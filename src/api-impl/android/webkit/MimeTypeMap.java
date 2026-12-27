/*
 * Copyright (C) 2007 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.webkit;

import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Two-way map that maps MIME-types to file extensions and vice versa.
 *
 * <p>See also {@link java.net.URLConnection#guessContentTypeFromName}
 * and {@link java.net.URLConnection#guessContentTypeFromStream}. This
 * class and {@code URLConnection} share the same MIME-type database.
 *
 * In ATL the map is this class's own; AOSP's is libcore.content.type.MimeMap, filled by DefaultMimeMapFactory.
 */
public class MimeTypeMap {
	private static final MimeTypeMap sMimeTypeMap = new MimeTypeMap();

	/* AOSP's default map: the mime.types of Debian's mime-support 3.64 (public domain) and, over it, the
	 * android.mime.types of frameworks/base/mime, put together by the rules of DefaultMimeMapFactory. A line is a
	 * MIME type, the extension it gets (after a "=" one that is another type's) and the other extensions that
	 * stand for it. */
	private static final String TABLE =
	    "application/andrew-inset ez\n" +
	    "application/annodex anx\n" +
	    "application/atom+xml atom\n" +
	    "application/atomcat+xml atomcat\n" +
	    "application/atomserv+xml atomsrv\n" +
	    "application/bbolin lin\n" +
	    "application/cu-seeme cu\n" +
	    "application/davmount+xml davmount\n" +
	    "application/dicom dcm\n" +
	    "application/dsptype tsp\n" +
	    "application/ecmascript es\n" +
	    "application/epub+zip epub\n" +
	    "application/font-sfnt =otf\n" +
	    "application/font-tdpfr pfr\n" +
	    "application/font-woff =woff\n" +
	    "application/futuresplash =spl\n" +
	    "application/gzip gz\n" +
	    "application/hta hta\n" +
	    "application/java-archive jar\n" +
	    "application/java-serialized-object ser\n" +
	    "application/java-vm class\n" +
	    "application/javascript js mjs\n" +
	    "application/json json\n" +
	    "application/ld+json jsonld\n" +
	    "application/lrc lrc\n" +
	    "application/m3g m3g\n" +
	    "application/mac-binhex40 hqx\n" +
	    "application/mac-compactpro =cpt\n" +
	    "application/mathematica nb nbp\n" +
	    "application/mbox mbox\n" +
	    "application/msaccess mdb\n" +
	    "application/msword doc dot\n" +
	    "application/mxf mxf\n" +
	    "application/octet-stream bin deploy msp msu\n" +
	    "application/oda oda\n" +
	    "application/oebps-package+xml opf\n" +
	    "application/ogg ogx\n" +
	    "application/onenote one onepkg onetmp onetoc2\n" +
	    "application/pdf pdf\n" +
	    "application/pgp-encrypted =pgp\n" +
	    "application/pgp-keys key\n" +
	    "application/pgp-signature pgp sig\n" +
	    "application/pics-rules prf\n" +
	    "application/pkix-cert cer\n" +
	    "application/postscript ps ai eps eps2 eps3 epsf epsi\n" +
	    "application/rar rar\n" +
	    "application/rdf+xml rdf\n" +
	    "application/rss+xml rss\n" +
	    "application/rtf =rtf\n" +
	    "application/sdp =sdp\n" +
	    "application/sla =stl\n" +
	    "application/smil+xml smi smil\n" +
	    "application/ttml+xml ttml dfxp\n" +
	    "application/vnd.android.haptics.vibration+xml ahv\n" +
	    "application/vnd.android.ota ota\n" +
	    "application/vnd.android.package-archive apk\n" +
	    "application/vnd.apple.mpegurl =m3u8\n" +
	    "application/vnd.apple.pkpass pkpass\n" +
	    "application/vnd.apple.pkpasses pkpasses\n" +
	    "application/vnd.cinderella cdy\n" +
	    "application/vnd.debian.binary-package =deb ddeb\n" +
	    "application/vnd.font-fontforge-sfd sfd\n" +
	    "application/vnd.google-earth.kml+xml kml\n" +
	    "application/vnd.google-earth.kmz kmz\n" +
	    "application/vnd.mozilla.xul+xml xul\n" +
	    "application/vnd.ms-excel xls xlb xlt\n" +
	    "application/vnd.ms-excel.addin.macroenabled.12 xlam\n" +
	    "application/vnd.ms-excel.sheet.binary.macroenabled.12 xlsb\n" +
	    "application/vnd.ms-excel.sheet.macroenabled.12 xlsm\n" +
	    "application/vnd.ms-excel.template.macroenabled.12 xltm\n" +
	    "application/vnd.ms-fontobject eot\n" +
	    "application/vnd.ms-officetheme thmx\n" +
	    "application/vnd.ms-pki.seccat cat\n" +
	    "application/vnd.ms-pki.stl stl\n" +
	    "application/vnd.ms-powerpoint ppt pot pps\n" +
	    "application/vnd.ms-powerpoint.addin.macroenabled.12 ppam\n" +
	    "application/vnd.ms-powerpoint.presentation.macroenabled.12 pptm\n" +
	    "application/vnd.ms-powerpoint.slide.macroenabled.12 sldm\n" +
	    "application/vnd.ms-powerpoint.slideshow.macroenabled.12 ppsm\n" +
	    "application/vnd.ms-powerpoint.template.macroenabled.12 potm\n" +
	    "application/vnd.ms-word.document.macroenabled.12 docm\n" +
	    "application/vnd.ms-word.template.macroenabled.12 dotm\n" +
	    "application/vnd.ms-wpl wpl\n" +
	    "application/vnd.oasis.opendocument.chart odc\n" +
	    "application/vnd.oasis.opendocument.database odb\n" +
	    "application/vnd.oasis.opendocument.formula odf\n" +
	    "application/vnd.oasis.opendocument.graphics odg\n" +
	    "application/vnd.oasis.opendocument.graphics-template otg\n" +
	    "application/vnd.oasis.opendocument.image odi\n" +
	    "application/vnd.oasis.opendocument.presentation odp\n" +
	    "application/vnd.oasis.opendocument.presentation-template otp\n" +
	    "application/vnd.oasis.opendocument.spreadsheet ods\n" +
	    "application/vnd.oasis.opendocument.spreadsheet-template ots\n" +
	    "application/vnd.oasis.opendocument.text odt\n" +
	    "application/vnd.oasis.opendocument.text-master odm\n" +
	    "application/vnd.oasis.opendocument.text-template ott\n" +
	    "application/vnd.oasis.opendocument.text-web oth\n" +
	    "application/vnd.openxmlformats-officedocument.presentationml.presentation pptx\n" +
	    "application/vnd.openxmlformats-officedocument.presentationml.slide sldx\n" +
	    "application/vnd.openxmlformats-officedocument.presentationml.slideshow ppsx\n" +
	    "application/vnd.openxmlformats-officedocument.presentationml.template potx\n" +
	    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet xlsx\n" +
	    "application/vnd.openxmlformats-officedocument.spreadsheetml.template xltx\n" +
	    "application/vnd.openxmlformats-officedocument.wordprocessingml.document docx\n" +
	    "application/vnd.openxmlformats-officedocument.wordprocessingml.template dotx\n" +
	    "application/vnd.rim.cod cod\n" +
	    "application/vnd.smaf mmf\n" +
	    "application/vnd.stardivision.calc sdc\n" +
	    "application/vnd.stardivision.chart sds\n" +
	    "application/vnd.stardivision.draw sda\n" +
	    "application/vnd.stardivision.impress sdd sdp\n" +
	    "application/vnd.stardivision.math =sdf\n" +
	    "application/vnd.stardivision.writer sdw vor\n" +
	    "application/vnd.stardivision.writer-global sgl\n" +
	    "application/vnd.sun.xml.calc sxc\n" +
	    "application/vnd.sun.xml.calc.template stc\n" +
	    "application/vnd.sun.xml.draw sxd\n" +
	    "application/vnd.sun.xml.draw.template std\n" +
	    "application/vnd.sun.xml.impress sxi\n" +
	    "application/vnd.sun.xml.impress.template sti\n" +
	    "application/vnd.sun.xml.math sxm\n" +
	    "application/vnd.sun.xml.writer sxw\n" +
	    "application/vnd.sun.xml.writer.global sxg\n" +
	    "application/vnd.sun.xml.writer.template stw\n" +
	    "application/vnd.symbian.install sis\n" +
	    "application/vnd.tcpdump.pcap cap pcap\n" +
	    "application/vnd.visio vsd vss vst vsw\n" +
	    "application/vnd.wap.wbxml wbxml\n" +
	    "application/vnd.wap.wmlc wmlc\n" +
	    "application/vnd.wap.wmlscriptc wmlsc\n" +
	    "application/vnd.wordperfect wpd\n" +
	    "application/vnd.wordperfect5.1 wp5\n" +
	    "application/vnd.youtube.yt =yt\n" +
	    "application/wasm wasm\n" +
	    "application/x-123 wk\n" +
	    "application/x-7z-compressed 7z\n" +
	    "application/x-abiword abw\n" +
	    "application/x-android-drm-fl fl\n" +
	    "application/x-apple-diskimage dmg\n" +
	    "application/x-bcpio bcpio\n" +
	    "application/x-bittorrent torrent\n" +
	    "application/x-cab cab\n" +
	    "application/x-cbr cbr\n" +
	    "application/x-cbz cbz\n" +
	    "application/x-cdf cdf cda\n" +
	    "application/x-cdlink vcd\n" +
	    "application/x-chess-pgn pgn\n" +
	    "application/x-comsol mph\n" +
	    "application/x-cpio cpio\n" +
	    "application/x-csh =csh\n" +
	    "application/x-debian-package deb udeb\n" +
	    "application/x-director dcr dir dxr\n" +
	    "application/x-dms dms\n" +
	    "application/x-doom wad\n" +
	    "application/x-dvi dvi\n" +
	    "application/x-flac =flac\n" +
	    "application/x-font pfa gsf pcf pfb\n" +
	    "application/x-font-pcf =pcf pcf.z\n" +
	    "application/x-freemind mm\n" +
	    "application/x-futuresplash spl\n" +
	    "application/x-ganttproject gan\n" +
	    "application/x-gnumeric gnumeric\n" +
	    "application/x-go-sgf sgf\n" +
	    "application/x-graphing-calculator gcf\n" +
	    "application/x-gtar gtar\n" +
	    "application/x-gtar-compressed tgz taz\n" +
	    "application/x-hdf hdf\n" +
	    "application/x-hwp hwp\n" +
	    "application/x-ica ica\n" +
	    "application/x-info info\n" +
	    "application/x-internet-signup ins isp\n" +
	    "application/x-iphone iii\n" +
	    "application/x-iso9660-image iso\n" +
	    "application/x-jam jam\n" +
	    "application/x-java-jnlp-file jnlp\n" +
	    "application/x-jmol jmz\n" +
	    "application/x-kchart chrt\n" +
	    "application/x-killustrator kil\n" +
	    "application/x-koan skp skd skm skt\n" +
	    "application/x-kpresenter kpr kpt\n" +
	    "application/x-kspread ksp\n" +
	    "application/x-kword kwd kwt\n" +
	    "application/x-latex latex\n" +
	    "application/x-lha lha\n" +
	    "application/x-lyx lyx\n" +
	    "application/x-lzh lzh\n" +
	    "application/x-lzx lzx\n" +
	    "application/x-maker frm book fb fbdoc fm frame maker\n" +
	    "application/x-mif mif\n" +
	    "application/x-mobipocket-ebook prc mobi\n" +
	    "application/x-mpegurl =m3u8\n" +
	    "application/x-ms-application application\n" +
	    "application/x-ms-manifest manifest\n" +
	    "application/x-ms-wmd wmd\n" +
	    "application/x-ms-wmz wmz\n" +
	    "application/x-msdos-program com bat dll exe\n" +
	    "application/x-msi msi\n" +
	    "application/x-netcdf nc\n" +
	    "application/x-ns-proxy-autoconfig pac\n" +
	    "application/x-nwc nwc\n" +
	    "application/x-object o\n" +
	    "application/x-oz-application oza\n" +
	    "application/x-pem-file pem\n" +
	    "application/x-pkcs12 p12 pfx\n" +
	    "application/x-pkcs7-certreqresp p7r\n" +
	    "application/x-pkcs7-crl crl\n" +
	    "application/x-python-code pyc pyo\n" +
	    "application/x-qgis qgs shp shx\n" +
	    "application/x-quicktimeplayer qtl\n" +
	    "application/x-rdp rdp\n" +
	    "application/x-redhat-package-manager rpm\n" +
	    "application/x-rss+xml =rss\n" +
	    "application/x-ruby rb\n" +
	    "application/x-scilab sci sce\n" +
	    "application/x-scilab-xcos xcos\n" +
	    "application/x-sh =sh\n" +
	    "application/x-shar shar\n" +
	    "application/x-shockwave-flash swf swfl\n" +
	    "application/x-silverlight scr\n" +
	    "application/x-sql sql\n" +
	    "application/x-stuffit sit sitx\n" +
	    "application/x-subrip srt\n" +
	    "application/x-sv4cpio sv4cpio\n" +
	    "application/x-sv4crc sv4crc\n" +
	    "application/x-tar tar\n" +
	    "application/x-tcl =tcl\n" +
	    "application/x-tex-gf gf\n" +
	    "application/x-tex-pk pk\n" +
	    "application/x-texinfo texinfo texi\n" +
	    "application/x-trash ~ % bak old sik\n" +
	    "application/x-troff t roff tr\n" +
	    "application/x-troff-man man\n" +
	    "application/x-troff-me me\n" +
	    "application/x-troff-ms ms\n" +
	    "application/x-ustar ustar\n" +
	    "application/x-wais-source src\n" +
	    "application/x-webarchive webarchive\n" +
	    "application/x-webarchive-xml webarchivexml\n" +
	    "application/x-wifi-config =xml\n" +
	    "application/x-wingz wz\n" +
	    "application/x-x509-ca-cert crt der\n" +
	    "application/x-x509-server-cert =crt\n" +
	    "application/x-x509-user-cert =crt\n" +
	    "application/x-xcf xcf\n" +
	    "application/x-xfig fig\n" +
	    "application/x-xpinstall xpi\n" +
	    "application/x-xz xz\n" +
	    "application/xhtml+xml xhtml xht\n" +
	    "application/xml =xml xsd\n" +
	    "application/xslt+xml xsl xslt\n" +
	    "application/xspf+xml xspf\n" +
	    "application/zip zip\n" +
	    "audio/3gpp 3ga\n" +
	    "audio/aac aac adt adts\n" +
	    "audio/aac-adts =aac\n" +
	    "audio/ac3 ac3 a52\n" +
	    "audio/amr amr\n" +
	    "audio/amr-wb awb\n" +
	    "audio/annodex axa\n" +
	    "audio/basic snd au\n" +
	    "audio/csound csd orc sco\n" +
	    "audio/flac flac\n" +
	    "audio/imelody imy\n" +
	    "audio/midi rtx kar mid midi rtttl xmf\n" +
	    "audio/mobile-xmf mxmf\n" +
	    "audio/mp3 =mp3\n" +
	    "audio/mp4 =m4a f4a f4b f4p m4b m4p\n" +
	    "audio/mpeg mp3 m4a m4r mp1 mp2 mpa mpega mpga\n" +
	    "audio/mpegurl =m3u\n" +
	    "audio/ogg oga ogg opus spx\n" +
	    "audio/prs.sid sid\n" +
	    "audio/sp-midi smf\n" +
	    "audio/x-aiff aif aifc aiff\n" +
	    "audio/x-gsm gsm\n" +
	    "audio/x-matroska mka\n" +
	    "audio/x-mpeg =mp3\n" +
	    "audio/x-mpegurl m3u m3u8\n" +
	    "audio/x-ms-wax wax\n" +
	    "audio/x-ms-wma wma\n" +
	    "audio/x-pn-realaudio ra ram rm\n" +
	    "audio/x-realaudio =ra\n" +
	    "audio/x-scpls pls\n" +
	    "audio/x-sd2 sd2\n" +
	    "audio/x-wav wav\n" +
	    "chemical/x-alchemy alc\n" +
	    "chemical/x-cache cac cache\n" +
	    "chemical/x-cache-csf csf\n" +
	    "chemical/x-cactvs-binary cbin cascii ctab\n" +
	    "chemical/x-cdx cdx\n" +
	    "chemical/x-cerius =cer\n" +
	    "chemical/x-chem3d c3d\n" +
	    "chemical/x-chemdraw chm\n" +
	    "chemical/x-cif cif\n" +
	    "chemical/x-cmdf cmdf\n" +
	    "chemical/x-cml cml\n" +
	    "chemical/x-compass cpa\n" +
	    "chemical/x-crossfire bsd\n" +
	    "chemical/x-csml csml csm\n" +
	    "chemical/x-ctx ctx\n" +
	    "chemical/x-cxf cxf cef\n" +
	    "chemical/x-embl-dl-nucleotide emb embl\n" +
	    "chemical/x-galactic-spc spc\n" +
	    "chemical/x-gamess-input inp gam gamin\n" +
	    "chemical/x-gaussian-checkpoint fch fchk\n" +
	    "chemical/x-gaussian-cube cub\n" +
	    "chemical/x-gaussian-input gau gjc gjf\n" +
	    "chemical/x-gaussian-log gal\n" +
	    "chemical/x-gcg8-sequence gcg\n" +
	    "chemical/x-genbank gen\n" +
	    "chemical/x-hin hin\n" +
	    "chemical/x-isostar istr ist\n" +
	    "chemical/x-jcamp-dx jdx dx\n" +
	    "chemical/x-kinemage kin\n" +
	    "chemical/x-macmolecule mcm\n" +
	    "chemical/x-macromodel-input mmd mmod\n" +
	    "chemical/x-mdl-molfile mol\n" +
	    "chemical/x-mdl-rdfile rd\n" +
	    "chemical/x-mdl-rxnfile rxn\n" +
	    "chemical/x-mdl-sdfile sd sdf\n" +
	    "chemical/x-mdl-tgf tgf\n" +
	    "chemical/x-mmcif mcif\n" +
	    "chemical/x-mol2 mol2\n" +
	    "chemical/x-molconn-z b\n" +
	    "chemical/x-mopac-graph gpt\n" +
	    "chemical/x-mopac-input mop mopcrt mpc zmt\n" +
	    "chemical/x-mopac-out moo\n" +
	    "chemical/x-mopac-vib mvb\n" +
	    "chemical/x-ncbi-asn1 =asn\n" +
	    "chemical/x-ncbi-asn1-ascii prt\n" +
	    "chemical/x-ncbi-asn1-binary val aso\n" +
	    "chemical/x-ncbi-asn1-spec asn\n" +
	    "chemical/x-pdb pdb ent\n" +
	    "chemical/x-rosdal ros\n" +
	    "chemical/x-swissprot sw\n" +
	    "chemical/x-vamas-iso14976 vms\n" +
	    "chemical/x-vmd vmd\n" +
	    "chemical/x-xtel xtel\n" +
	    "chemical/x-xyz xyz\n" +
	    "font/collection ttc\n" +
	    "font/otf =ttf\n" +
	    "font/sfnt =ttf\n" +
	    "font/ttf ttf otf\n" +
	    "font/woff woff\n" +
	    "font/woff2 woff2\n" +
	    "image/avif avif\n" +
	    "image/bmp =bmp\n" +
	    "image/gif gif\n" +
	    "image/heic heic\n" +
	    "image/heic-sequence heics\n" +
	    "image/heif heif hif\n" +
	    "image/heif-sequence heifs\n" +
	    "image/ico cur\n" +
	    "image/ief ief\n" +
	    "image/jp2 jp2 jpg2\n" +
	    "image/jpeg jpg jpe jpeg\n" +
	    "image/jpm jpm\n" +
	    "image/jpx jpx jpf\n" +
	    "image/pcx pcx\n" +
	    "image/png png\n" +
	    "image/svg+xml svg svgz\n" +
	    "image/tiff tiff tif\n" +
	    "image/vnd.djvu djvu djv\n" +
	    "image/vnd.microsoft.icon =ico\n" +
	    "image/vnd.wap.wbmp wbmp\n" +
	    "image/webp webp\n" +
	    "image/x-adobe-dng dng\n" +
	    "image/x-canon-cr2 cr2\n" +
	    "image/x-canon-crw crw\n" +
	    "image/x-cmu-raster ras\n" +
	    "image/x-coreldraw cdr\n" +
	    "image/x-coreldrawpattern pat\n" +
	    "image/x-coreldrawtemplate cdt\n" +
	    "image/x-corelphotopaint cpt\n" +
	    "image/x-epson-erf erf\n" +
	    "image/x-fuji-raf raf\n" +
	    "image/x-icon ico\n" +
	    "image/x-jg art\n" +
	    "image/x-jng jng\n" +
	    "image/x-ms-bmp bmp\n" +
	    "image/x-nikon-nef nef\n" +
	    "image/x-nikon-nrw nrw\n" +
	    "image/x-olympus-orf orf\n" +
	    "image/x-panasonic-rw2 rw2\n" +
	    "image/x-pentax-pef pef\n" +
	    "image/x-photoshop psd\n" +
	    "image/x-portable-anymap pnm\n" +
	    "image/x-portable-bitmap pbm\n" +
	    "image/x-portable-graymap pgm\n" +
	    "image/x-portable-pixmap ppm\n" +
	    "image/x-rgb rgb\n" +
	    "image/x-samsung-srw srw\n" +
	    "image/x-sony-arw arw\n" +
	    "image/x-xbitmap xbm\n" +
	    "image/x-xpixmap xpm\n" +
	    "image/x-xwindowdump xwd\n" +
	    "message/rfc822 eml\n" +
	    "model/iges igs iges\n" +
	    "model/mesh msh mesh silo\n" +
	    "model/vrml =wrl\n" +
	    "model/x3d+binary x3db\n" +
	    "model/x3d+vrml x3dv\n" +
	    "model/x3d+xml x3d\n" +
	    "multipart/related mht\n" +
	    "text/cache-manifest appcache\n" +
	    "text/calendar ics icz\n" +
	    "text/comma-separated-values csv\n" +
	    "text/css css\n" +
	    "text/csv =csv\n" +
	    "text/h323 323\n" +
	    "text/html html htm shtml\n" +
	    "text/iuls uls\n" +
	    "text/markdown md markdown\n" +
	    "text/mathml mml\n" +
	    "text/plain txt asc brf diff po text\n" +
	    "text/richtext =rtx\n" +
	    "text/rtf rtf\n" +
	    "text/scriptlet sct wsc\n" +
	    "text/tab-separated-values tsv\n" +
	    "text/texmacs tm\n" +
	    "text/text phps\n" +
	    "text/turtle ttl\n" +
	    "text/vcard =vcf vcard\n" +
	    "text/vnd.sun.j2me.app-descriptor jad\n" +
	    "text/vnd.wap.wml wml\n" +
	    "text/vnd.wap.wmlscript wmls\n" +
	    "text/x-bibtex bib\n" +
	    "text/x-boo boo\n" +
	    "text/x-c++hdr hpp h++ hh hxx\n" +
	    "text/x-c++src cpp c++ cc cxx\n" +
	    "text/x-chdr h\n" +
	    "text/x-component htc\n" +
	    "text/x-csh csh\n" +
	    "text/x-csrc c\n" +
	    "text/x-diff =diff patch\n" +
	    "text/x-dsrc d\n" +
	    "text/x-haskell hs\n" +
	    "text/x-java java\n" +
	    "text/x-lilypond ly\n" +
	    "text/x-literate-haskell lhs\n" +
	    "text/x-moc moc\n" +
	    "text/x-pascal p pas\n" +
	    "text/x-pcs-gcd gcd\n" +
	    "text/x-perl pl pm\n" +
	    "text/x-python py\n" +
	    "text/x-scala scala\n" +
	    "text/x-setext etx\n" +
	    "text/x-sfv sfv\n" +
	    "text/x-sh sh\n" +
	    "text/x-tcl tcl tk\n" +
	    "text/x-tex tex cls ltx sty\n" +
	    "text/x-vcalendar vcs\n" +
	    "text/x-vcard vcf\n" +
	    "text/xml xml\n" +
	    "video/3gpp 3gpp 3gp\n" +
	    "video/3gpp2 3gpp2 3g2 3gp2\n" +
	    "video/annodex axv\n" +
	    "video/avi avi\n" +
	    "video/dl dl\n" +
	    "video/dv dif dv\n" +
	    "video/fli fli\n" +
	    "video/gl gl\n" +
	    "video/m4v =m4v\n" +
	    "video/mp2p =mpeg\n" +
	    "video/mp2t =ts m2ts mts\n" +
	    "video/mp2ts ts\n" +
	    "video/mp4 mp4 f4v m4v mp4v mpeg4\n" +
	    "video/mpeg mpeg m1v m2t m2v mp1v mp2v mpe mpeg1 mpeg2 mpg mpv1 mpv2\n" +
	    "video/ogg ogv\n" +
	    "video/quicktime mov qt\n" +
	    "video/vnd.mpegurl mxu\n" +
	    "video/vnd.youtube.yt yt\n" +
	    "video/webm webm\n" +
	    "video/x-flv flv\n" +
	    "video/x-la-asf lsf lsx\n" +
	    "video/x-matroska mkv mpv\n" +
	    "video/x-mng mng\n" +
	    "video/x-ms-asf asf asx\n" +
	    "video/x-ms-wm wm\n" +
	    "video/x-ms-wmv wmv\n" +
	    "video/x-ms-wmx wmx\n" +
	    "video/x-ms-wvx wvx\n" +
	    "video/x-msvideo =avi\n" +
	    "video/x-sgi-movie movie\n" +
	    "video/x-webex wrf\n" +
	    "x-conference/x-cooltalk ice\n" +
	    "x-epoc/x-sisx-app sisx\n" +
	    "x-world/x-vrml vrm vrml wrl\n";

	/* filled at the first question */
	private HashMap<String, String> mimeToExtension;
	private HashMap<String, String> extensionToMime;

	private MimeTypeMap() {
	}

	private synchronized void load() {
		if (extensionToMime != null)
			return;
		HashMap<String, String> toExtension = new HashMap<>(974);
		HashMap<String, String> toMime = new HashMap<>(1258);
		for (String line : TABLE.split("\n")) {
			String[] parts = line.split(" ");
			boolean own = parts[1].charAt(0) != '=';
			toExtension.put(parts[0], own ? parts[1] : parts[1].substring(1));
			for (int i = own ? 1 : 2; i < parts.length; i++)
				toMime.put(parts[i], parts[0]);
		}
		mimeToExtension = toExtension;
		extensionToMime = toMime;
	}

	private static String lookup(HashMap<String, String> map, String key) {
		return key == null || key.isEmpty() ? null : map.get(key.toLowerCase(Locale.ROOT));
	}

	/**
	 * Returns the file extension or an empty string if there is no
	 * extension. This method is a convenience method for obtaining the
	 * extension of a url and has undefined results for other Strings.
	 * @param url
	 * @return The file extension of the given url.
	 */
	public static String getFileExtensionFromUrl(String url) {
		if (url != null && !url.isEmpty()) {
			int fragment = url.lastIndexOf('#');
			if (fragment > 0)
				url = url.substring(0, fragment);

			int query = url.lastIndexOf('?');
			if (query > 0)
				url = url.substring(0, query);

			int filenamePos = url.lastIndexOf('/');
			String filename = 0 <= filenamePos ? url.substring(filenamePos + 1) : url;

			// if the filename contains special characters, we don't
			// consider it valid for our matching purposes:
			if (!filename.isEmpty() && Pattern.matches("[a-zA-Z_0-9\\.\\-\\(\\)\\%]+", filename)) {
				int dotPos = filename.lastIndexOf('.');
				if (0 <= dotPos)
					return filename.substring(dotPos + 1);
			}
		}
		return "";
	}

	/**
	 * Return {@code true} if the given MIME type has an entry in the map.
	 * @param mimeType A MIME type (i.e. text/plain)
	 */
	public boolean hasMimeType(String mimeType) {
		return getExtensionFromMimeType(mimeType) != null;
	}

	/**
	 * Return the MIME type for the given extension.
	 * @param extension A file extension without the leading '.'
	 * @return The MIME type for the given extension or {@code null} if there is none.
	 */
	public String getMimeTypeFromExtension(String extension) {
		load();
		return lookup(extensionToMime, extension);
	}

	/* AOSP keeps this for its native code */
	private static String mimeTypeFromExtension(String extension) {
		return getSingleton().getMimeTypeFromExtension(extension);
	}

	/**
	 * Return {@code true} if the given extension has a registered MIME type.
	 * @param extension A file extension without the leading '.'
	 */
	public boolean hasExtension(String extension) {
		return getMimeTypeFromExtension(extension) != null;
	}

	/**
	 * Return the registered extension for the given MIME type. Note that some
	 * MIME types map to multiple extensions. This call will return the most
	 * common extension for the given MIME type.
	 * @param mimeType A MIME type (i.e. text/plain)
	 * @return The extension for the given MIME type or {@code null} if there is none.
	 */
	public String getExtensionFromMimeType(String mimeType) {
		load();
		return lookup(mimeToExtension, mimeType);
	}

	/**
	 * Get the singleton instance of MimeTypeMap.
	 * @return The singleton instance of the MIME-type map.
	 */
	public static MimeTypeMap getSingleton() {
		return sMimeTypeMap;
	}
}
