package io.github.arlol.githubcheck.client;

/**
 * The stores a repository's or an organization's secrets can be in. Each has
 * the same endpoints under a path of its own and a public key of its own, and
 * shares nothing with the others.
 */
public enum SecretStore {

	ACTIONS("actions", "Actions"), DEPENDABOT("dependabot", "Dependabot"),
	CODESPACES("codespaces", "Codespaces"),
	/** What Copilot's cloud agent gets. */
	AGENTS("agents", "Agents");

	private final String path;
	private final String label;

	SecretStore(String path, String label) {
		this.path = path;
		this.label = label;
	}

	/** What the endpoints and the keys of the values start with. */
	public String path() {
		return path;
	}

	/** What a message calls it. */
	String label() {
		return label;
	}

}
