package com.sun.glass.ui.monocle;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** Exercises the released compositor directly, including exact pixel results. */
public final class FramebufferProbe {

	private FramebufferProbe() {
	}

	/**
	 * Verifies clipping, source buffer ownership and a second opaque upload.
	 * @param args unused
	 */
	public static void main(String[] args) {
		for (boolean bytes : new boolean[] { false, true }) {
			for (ByteOrder order : new ByteOrder[] { ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN }) {
				for (int[] rectangle : new int[][] { { 2, 1, 4, 3 }, { -2, -1, 5, 4 }, { 6, 4, 5, 4 },
						{ 0, 0, 8, 6 } }) {
					verify(bytes, order, rectangle);
				}
			}
		}
		System.out.println("FRAMEBUFFER_CHECKS_PASSED cases=16 (two uploads per case)");
	}

	private static void verify(boolean bytes, ByteOrder order, int[] rectangle) {
		int x = rectangle[0];
		int y = rectangle[1];
		int width = rectangle[2];
		int height = rectangle[3];
		ByteBuffer destination = ByteBuffer.allocate(8 * 6 * 4).order(order);
		Framebuffer framebuffer = new Framebuffer(destination, 8, 6, 32, true);
		// Extra source capacity models a formerly larger frame being reused.
		Buffer source = bytes ? ByteBuffer.allocate(128 * 4).order(order) : IntBuffer.allocate(128);
		for (int upload = 0; upload < 2; upload++) {
			int colour = upload == 0 ? 0xff208040 : 0xff204080;
			IntBuffer values = source instanceof IntBuffer ints ? ints : ((ByteBuffer) source).asIntBuffer();
			for (int i = 0; i < width * height; i++) {
				values.put(i, colour);
			}
			int position = source.position();
			int limit = source.limit();
			framebuffer.composePixels(source, x, y, width, height, 1);
			// Read a duplicate so verification does not reset the framebuffer itself.
			IntBuffer pixels = destination.duplicate().clear().order(order).asIntBuffer();
			for (int py = 0; py < 6; py++) {
				for (int px = 0; px < 8; px++) {
					int expected = px >= x && px < x + width && py >= y && py < y + height ? colour : 0;
					if (pixels.get(py * 8 + px) != expected) {
						throw new AssertionError("Wrong pixel at " + px + "," + py + "; bytes=" + bytes
								+ "; order=" + order + "; upload=" + upload);
					}
				}
			}
			if (source.position() != position || source.limit() != limit) {
				throw new AssertionError("Source state changed: position=" + source.position() + " limit="
						+ source.limit() + " capacity=" + source.capacity());
			}
		}
	}
}
