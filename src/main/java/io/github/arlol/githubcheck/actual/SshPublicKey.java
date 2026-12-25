package io.github.arlol.githubcheck.actual;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * An SSH public key without its comment, which GitHub drops. No message here
 * quotes the text it was given: it may be a private key.
 */
public record SshPublicKey(
		String type,
		String base64
) {

	/**
	 * @throws IllegalArgumentException when the text has no key in it
	 */
	public static SshPublicKey parse(String text) {
		String[] parts = text.strip().split("\\s+", 3);
		if (parts.length < 2) {
			throw new IllegalArgumentException("not an SSH public key");
		}
		return new SshPublicKey(parts[0], parts[1]);
	}

	/** As {@code ssh-keygen -l} and GitHub's settings page show it. */
	public String fingerprint() {
		return "SHA256:" + Base64.getEncoder()
				.withoutPadding()
				.encodeToString(sha256(decoded()));
	}

	/** The type and the key, as the first two words of a {@code .pub} file. */
	@Override
	public String toString() {
		return type + " " + base64;
	}

	private byte[] decoded() {
		try {
			return Base64.getDecoder().decode(base64);
		} catch (IllegalArgumentException _) {
			// GitHub's own examples are not Base64. Any stable value will do.
			return base64.getBytes(StandardCharsets.UTF_8);
		}
	}

	private static byte[] sha256(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 not available", e);
		}
	}

}
