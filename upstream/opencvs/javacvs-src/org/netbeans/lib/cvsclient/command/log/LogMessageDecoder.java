package org.netbeans.lib.cvsclient.command.log;

import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * LibreCVS upstream-patch: decodes a commit comment in the encoding it was written in. CVS stores the bytes of the
 * committing client, so the comments of one repository can be in different encodings. A comment is written by one
 * client and is therefore decoded as a whole: a single line can be valid UTF-8 by chance.
 */
final class LogMessageDecoder {

  private LogMessageDecoder() {
  }

  /**
   * The comment made of {@code lines} (the server's bytes, without line breaks), joined with {@code \n}: valid UTF-8 is
   * UTF-8, anything else is in {@code charset}; when that is UTF-8 itself, in the operating system's encoding.
   */
  static @NotNull String decode(@NotNull List<byte[]> lines, @NotNull Charset charset) {
    final ByteArrayOutputStream joined = new ByteArrayOutputStream();
    for (int i = 0; i < lines.size(); i++) {
      if (i > 0) joined.write('\n');
      joined.writeBytes(lines.get(i));
    }
    final byte[] bytes = joined.toByteArray();
    try {
      // A new decoder reports malformed input instead of replacing it.
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
    catch (CharacterCodingException e) {
      return new String(bytes, StandardCharsets.UTF_8.equals(charset) ? nativeCharset() : charset);
    }
  }

  private static @NotNull Charset nativeCharset() {
    final String name = System.getProperty("native.encoding");
    return name != null && Charset.isSupported(name) ? Charset.forName(name) : StandardCharsets.UTF_8;
  }
}
