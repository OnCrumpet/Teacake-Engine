package android.atl;

import java.io.IOException;
import java.io.InputStream;

/** What the first bytes of an image file say about it. Apps ask for the size of each photo (inJustDecodeBounds) before
 * they decode a small version of it; unpacking all of it for that took a tenth of a second and more. */
public final class ImageHeader {
	public int width, height;
	public String mimeType;
	public boolean opaque, gray;

	private InputStream mIn;
	private byte[] mRead = new byte[64];
	private int mLength;

	/** null if the file is of another format or unusual; what was read is then in read() */
	public static ImageHeader read(InputStream in, java.io.ByteArrayOutputStream read) throws IOException {
		ImageHeader header = new ImageHeader();
		header.mIn = in;
		boolean known;
		try {
			known = header.parse();
		} catch (java.io.EOFException e) {
			known = false;
		}
		read.write(header.mRead, 0, header.mLength);
		return known && header.width > 0 && header.height > 0 ? header : null;
	}

	/* so many bytes of the file are in mRead afterwards */
	private void need(int length) throws IOException {
		if (length > mRead.length)
			mRead = java.util.Arrays.copyOf(mRead, Math.max(length, mRead.length * 2));
		while (mLength < length) {
			int n = mIn.read(mRead, mLength, length - mLength);
			if (n <= 0)
				throw new java.io.EOFException();
			mLength += n;
		}
	}

	private int u8(int at) {
		return mRead[at] & 0xFF;
	}

	private int be16(int at) {
		return u8(at) << 8 | u8(at + 1);
	}

	private int be32(int at) {
		return be16(at) << 16 | be16(at + 2);
	}

	private int le16(int at) {
		return u8(at) | u8(at + 1) << 8;
	}

	private int le24(int at) {
		return le16(at) | u8(at + 2) << 16;
	}

	private boolean parse() throws IOException {
		need(12);
		if (be32(0) == 0x89504E47 && be32(4) == 0x0D0A1A0A) { /* PNG: IHDR comes first */
			need(26);
			if (be32(12) != 0x49484452)
				return false;
			width = be32(16);
			height = be32(20);
			int type = u8(25);
			opaque = type == 0 || type == 2; /* but for a tRNS chunk, which hardly any has */
			gray = type == 0;
			mimeType = "image/png";
			return true;
		}
		if (be16(0) == 0xFFD8) {
			mimeType = "image/jpeg";
			opaque = true;
			return parseJpeg();
		}
		if (be32(0) == 0x52494646 && be32(8) == 0x57454250) { /* RIFF....WEBP */
			need(30);
			mimeType = "image/webp";
			switch (be32(12)) {
				case 0x56503858: /* VP8X */
					width = le24(24) + 1;
					height = le24(27) + 1;
					opaque = (u8(20) & 0x10) == 0;
					return true;
				case 0x56503820: /* "VP8 " */
					if (u8(23) != 0x9D || u8(24) != 0x01 || u8(25) != 0x2A)
						return false;
					width = le16(26) & 0x3FFF;
					height = le16(28) & 0x3FFF;
					opaque = true;
					return true;
				case 0x5650384C: /* VP8L */
					if (u8(20) != 0x2F)
						return false;
					width = ((u8(22) & 0x3F) << 8 | u8(21)) + 1;
					height = ((u8(24) & 0x0F) << 10 | u8(23) << 2 | u8(22) >> 6) + 1;
					opaque = (u8(24) & 0x10) == 0;
					return true;
				default:
					return false;
			}
		}
		if (be32(0) == 0x47494638) { /* GIF8 */
			width = le16(6);
			height = le16(8);
			mimeType = "image/gif";
			return true;
		}
		return false;
	}

	/* the segments up to the frame header, past EXIF data and thumbnails */
	private boolean parseJpeg() throws IOException {
		int at = 2;
		while (at < 32 << 20) {
			need(at + 4);
			if (u8(at) != 0xFF)
				return false;
			int marker = u8(at + 1);
			if (marker == 0xFF) { /* a fill byte */
				at++;
				continue;
			}
			if (marker == 0x01 || marker >= 0xD0 && marker <= 0xD8) {
				at += 2;
				continue;
			}
			if (marker == 0xD9 || marker == 0xDA)
				return false;
			if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
				need(at + 10);
				height = be16(at + 5);
				width = be16(at + 7);
				gray = u8(at + 9) == 1;
				return true;
			}
			at += 2 + be16(at + 2);
		}
		return false;
	}
}
