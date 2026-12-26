package io.github.arlol.githubcheck.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Set;
import java.time.LocalDate;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;

class StateStoreTest {

	/** What a drifty that did not record owners wrote. */
	private static final String OWNERLESS = """
			{
			  "version": 1,
			  "salt": "abcd",
			  "repositories": {
			    "repo": {
			      "action_secrets": {
			        "A": {"updated_at": "t", "value_hash": "h1"}
			      },
			      "dependabot_secrets": {
			        "D": {"updated_at": "t", "value_hash": "h2"}
			      },
			      "environment_secrets": {
			        "prod": {"E": {"updated_at": "t", "value_hash": "h3"}}
			      },
			      "webhook_secrets": {
			        "W": {"updated_at": "t", "value_hash": "h4"}
			      }
			    },
			    "elsewhere": {
			      "action_secrets": {
			        "A": {"updated_at": "t", "value_hash": "h5"}
			      }
			    }
			  }
			}
			""";

	private static final ObjectMapper JSON = new ObjectMapper();

	private final StateStore store = new StateStore();

	@Test
	void load_returnsEmptyState_whenFileAbsent(@TempDir Path dir)
			throws Exception {
		var state = store.load(dir.resolve("missing.json"));
		assertThat(
				state.actionSecretRecord(new RepoRef("owner", "repo"), "NAME")
		).isNull();
	}

	@Test
	void eachStoreKeepsItsOwnRecordOfOneName(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var repo = new RepoRef("owner", "repo");
		var state = new DriftyState();
		for (SecretStore each : SecretStore.values()) {
			state.recordSecret(each, repo, "PAT", "t", each.name());
		}
		store.save(path, state);
		var loaded = store.load(path);

		for (SecretStore each : SecretStore.values()) {
			assertThat(loaded.secretRecord(each, repo, "PAT"))
					.isEqualTo(new DriftyState.SecretRecord("t", each.name()));
		}
		for (SecretStore forgotten : SecretStore.values()) {
			var one = store.load(path);
			one.forgetSecret(forgotten, repo, "PAT");

			for (SecretStore each : SecretStore.values()) {
				assertThat(one.secretRecord(each, repo, "PAT") == null)
						.as("%s after forgetting %s", each, forgotten)
						.isEqualTo(each == forgotten);
			}
		}
	}

	@Test
	void save_thenLoad_roundTripsSecretRecords(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"DB_PASS",
				"2024-02-01T00:00:00Z",
				state.hash("db")
		);
		store.save(path, state);

		var loaded = store.load(path);

		var action = loaded
				.actionSecretRecord(new RepoRef("owner", "repo"), "PAT");
		assertThat(action.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(action.valueHash()).isEqualTo(state.hash("value"));

		var env = loaded.environmentSecretRecord(
				new RepoRef("owner", "repo"),
				"production",
				"DB_PASS"
		);
		assertThat(env.updatedAt()).isEqualTo("2024-02-01T00:00:00Z");
		assertThat(env.valueHash()).isEqualTo(state.hash("db"));
	}

	/**
	 * The file holds salted hashes of every secret drifty pushed and the bodies
	 * of every GET it cached — organization settings, member logins, webhook
	 * payload URLs. Default umask on a shared CI runner makes that
	 * world-readable, and it sits next to the config by default, so it is not
	 * somewhere a user thinks to look.
	 * <p>
	 * Skipped where POSIX modes do not exist: drifty ships a Windows binary and
	 * the file inherits the directory's ACL there, which is that platform's
	 * answer rather than a gap.
	 */
	@Test
	@EnabledOnOs({ OS.LINUX, OS.MAC })
	void save_writesAFileOnlyItsOwnerCanRead(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);

		store.save(path, state);

		assertThat(Files.getPosixFilePermissions(path))
				.containsExactlyInAnyOrder(
						PosixFilePermission.OWNER_READ,
						PosixFilePermission.OWNER_WRITE
				);
	}

	/**
	 * Saving over a file an earlier drifty left world-readable tightens it. The
	 * move replaces the inode, so the mode that lands is the temp file's and
	 * not whatever was there — which is the only reason an upgrade fixes an
	 * existing state file rather than leaving it as it found it.
	 */
	@Test
	@EnabledOnOs({ OS.LINUX, OS.MAC })
	void save_tightensAFileAnEarlierRunLeftReadable(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		Files.writeString(path, "{}");
		Files.setPosixFilePermissions(
				path,
				PosixFilePermissions.fromString("rw-r--r--")
		);
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);

		store.save(path, state);

		assertThat(Files.getPosixFilePermissions(path)).doesNotContain(
				PosixFilePermission.GROUP_READ,
				PosixFilePermission.OTHERS_READ
		);
	}

	@Test
	void save_writesNoFile_whenStateRecordsNothing(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.hash("value");

		store.save(path, state);

		assertThat(path).doesNotExist();
	}

	@Test
	void save_writesNoFile_whenLoadedRepositoriesHoldNoSecrets(
			@TempDir Path dir
	) throws Exception {
		var source = dir.resolve("source.json");
		Files.writeString(source, """
				{
				  "version": 1,
				  "salt": "abc",
				  "repositories": {
				    "repo": {
				      "action_secrets": {},
				      "environment_secrets": { "production": {} }
				    }
				  }
				}
				""");
		var path = dir.resolve("drifty-state.json");

		store.save(path, store.load(source));

		assertThat(path).doesNotExist();
	}

	@Test
	void save_leavesFileUntouched_whenStateIsUnchanged(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		store.save(path, state);
		var before = FileTime.fromMillis(0);
		Files.setLastModifiedTime(path, before);

		store.save(path, store.load(path));

		assertThat(Files.getLastModifiedTime(path)).isEqualTo(before);
	}

	@Test
	void save_overwritesFile_whenARecordChanged(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		store.save(path, state);

		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-03-01T00:00:00Z",
				state.hash("rotated")
		);
		store.save(path, state);

		var record = store.load(path)
				.actionSecretRecord(new RepoRef("owner", "repo"), "PAT");
		assertThat(record.updatedAt()).isEqualTo("2024-03-01T00:00:00Z");
		assertThat(record.valueHash()).isEqualTo(state.hash("rotated"));
	}

	@Test
	void stateFileWithoutOrganizations_stillLoads(@TempDir Path dir)
			throws Exception {
		Path file = dir.resolve("drifty-state.json");
		Files.writeString(file, """
				{
				  "version": 1,
				  "salt": "abcd",
				  "repositories": {
				    "drifty": {
				      "action_secrets": {
				        "PAT": {"updated_at": "t", "value_hash": "h"}
				      }
				    }
				  }
				}
				""");

		DriftyState state = new StateStore().load(file);
		state.assignOwners(Map.of("drifty", Set.of("my-org")));

		assertThat(
				state.actionSecretRecord(new RepoRef("my-org", "drifty"), "PAT")
		).isNotNull();
		assertThat(state.orgSecretRecord(SecretStore.ACTIONS, "my-org", "PAT"))
				.isNull();
		assertThat(
				state.secretRecord(
						SecretStore.DEPENDABOT,
						new RepoRef("my-org", "drifty"),
						"PAT"
				)
		).isNull();
	}

	/**
	 * The first run after the upgrade: the one account with a repository of
	 * that name takes over every section, and the file says so from then on.
	 */
	@Test
	void aRecordWithoutAnOwnerGoesToTheOnlyAccountItCanMean(@TempDir Path dir)
			throws Exception {
		Path file = dir.resolve("drifty-state.json");
		Files.writeString(file, OWNERLESS);
		var state = store.load(file);

		state.assignOwners(Map.of("repo", Set.of("acme")));
		store.save(file, state);

		var repo = new RepoRef("acme", "repo");
		var loaded = store.load(file);
		assertThat(loaded.actionSecretRecord(repo, "A").valueHash())
				.isEqualTo("h1");
		assertThat(
				loaded.secretRecord(SecretStore.DEPENDABOT, repo, "D")
						.valueHash()
		).isEqualTo("h2");
		assertThat(
				loaded.environmentSecretRecord(repo, "prod", "E").valueHash()
		).isEqualTo("h3");
		assertThat(loaded.webhookSecretRecord(repo, "W").valueHash())
				.isEqualTo("h4");
		var repositories = new ObjectMapper().readTree(file.toFile())
				.get("repositories");
		// Another config may use the same file, so a name this one does not
		// declare is not its business.
		assertThat(repositories.fieldNames()).toIterable()
				.containsExactlyInAnyOrder("acme/repo", "elsewhere");
	}

	/**
	 * Dropped, not kept: once the config names only one of the two accounts,
	 * the record would pass for that one's and permit a deletion.
	 */
	@Test
	void aRecordWithoutAnOwnerIsNobodysWhenTwoAccountsFit(@TempDir Path dir)
			throws Exception {
		Path file = dir.resolve("drifty-state.json");
		Files.writeString(file, OWNERLESS);
		var state = store.load(file);

		state.assignOwners(Map.of("repo", Set.of("acme", "umbrella")));
		store.save(file, state);
		var loaded = store.load(file);
		loaded.assignOwners(Map.of("repo", Set.of("acme")));

		assertThat(loaded.actionSecretRecord(new RepoRef("acme", "repo"), "A"))
				.isNull();
		assertThat(
				loaded.actionSecretRecord(new RepoRef("umbrella", "repo"), "A")
		).isNull();
	}

	/** With nothing left to record, the file still has to lose the record. */
	@Test
	void theOnlyRecordOfAFileIsDroppedFromItToo(@TempDir Path dir)
			throws Exception {
		Path file = dir.resolve("drifty-state.json");
		Files.writeString(file, """
				{"version": 1, "salt": "s", "repositories": {
				  "repo": {"action_secrets": {
				    "A": {"updated_at": "t", "value_hash": "h"}}}}}
				""");
		var state = store.load(file);

		state.assignOwners(Map.of("repo", Set.of("acme", "umbrella")));
		store.save(file, state);
		var loaded = store.load(file);
		loaded.assignOwners(Map.of("repo", Set.of("acme")));

		assertThat(loaded.actionSecretRecord(new RepoRef("acme", "repo"), "A"))
				.isNull();
	}

	/** An older drifty adds one when it runs after a newer one. */
	@Test
	void aRecordWithoutAnOwnerDoesNotReplaceOneThatHasIt(@TempDir Path dir)
			throws Exception {
		Path file = dir.resolve("drifty-state.json");
		Files.writeString(file, OWNERLESS);
		var state = store.load(file);
		var repo = new RepoRef("acme", "repo");
		state.recordActionSecret(repo, "A", "t", "own");

		state.assignOwners(Map.of("repo", Set.of("acme")));

		assertThat(state.actionSecretRecord(repo, "A").valueHash())
				.isEqualTo("own");
	}

	@Test
	void saveWritesOnlyOrgRecords(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordOrgSecret(
				SecretStore.ACTIONS,
				"my-org",
				"PAT",
				"t",
				state.hash("v")
		);

		new StateStore().save(file, state);

		assertThat(Files.readString(file)).contains("\"organizations\"");
	}

	/**
	 * Reading an organization record back is the only thing that makes Jackson
	 * construct an {@code OrgState}, and the native-image reachability metadata
	 * is generated from what the test suite traces. Without this round trip the
	 * generated metadata carries no constructor for it, and the native binary
	 * fails on the first state file that holds an org secret.
	 */
	@Test
	void save_thenLoad_roundTripsOrgSecretRecords(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordOrgSecret(
				SecretStore.ACTIONS,
				"my-org",
				"NPM_TOKEN",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		store.save(path, state);

		var record = store.load(path)
				.orgSecretRecord(SecretStore.ACTIONS, "my-org", "NPM_TOKEN");

		assertThat(record.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(record.valueHash()).isEqualTo(state.hash("value"));
	}

	@Test
	void save_thenLoad_roundTripsPrivateRegistryRecords(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		assertThat(state.isEmpty()).isTrue();
		state.recordPrivateRegistry(
				"my-org",
				"NPM_REGISTRY_SECRET",
				"t",
				"h",
				"a"
		);
		store.save(path, state);

		var loaded = store.load(path);

		assertThat(Files.readString(path)).contains("\"private_registries\"");
		assertThat(
				loaded.privateRegistryRecord("my-org", "NPM_REGISTRY_SECRET")
		).isEqualTo(new DriftyState.SecretRecord("t", "h", "a"));
		loaded.forgetPrivateRegistry("my-org", "NPM_REGISTRY_SECRET");
		assertThat(loaded.isEmpty()).isTrue();
	}

	/**
	 * Same reason as the org round trip: the {@code webhook_secrets} field is
	 * only traced into the native-image metadata when a test reads it back.
	 */
	@Test
	void save_thenLoad_roundTripsWebhookSecretRecords(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordWebhookSecret(
				new RepoRef("owner", "repo"),
				"ci",
				"2024-01-01T00:00:00Z",
				state.hash("hook")
		);
		state.recordOrgWebhookSecret(
				"my-org",
				"audit",
				"2024-02-01T00:00:00Z",
				state.hash("org-hook")
		);
		store.save(path, state);

		var loaded = store.load(path);

		assertThat(Files.readString(path)).contains("\"webhook_secrets\"");
		var repo = loaded
				.webhookSecretRecord(new RepoRef("owner", "repo"), "ci");
		assertThat(repo.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(repo.valueHash()).isEqualTo(state.hash("hook"));
		var org = loaded.orgWebhookSecretRecord("my-org", "audit");
		assertThat(org.updatedAt()).isEqualTo("2024-02-01T00:00:00Z");
		assertThat(org.valueHash()).isEqualTo(state.hash("org-hook"));
	}

	/** Same reason again: each store's section has to be traced. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void save_thenLoad_roundTripsTheSecretsOfEveryOtherStore(
			SecretStore secrets,
			@TempDir Path dir
	) throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.recordSecret(
				secrets,
				new RepoRef("owner", "repo"),
				"NPM_TOKEN",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		state.recordOrgSecret(secrets, "my-org", "PAT", "t", "org");
		store.save(path, state);

		var loaded = store.load(path);

		assertThat(Files.readString(path)).containsSubsequence(
				"\"" + secrets.path() + "_secrets\"",
				"\"" + secrets.path() + "_secrets\""
		);
		assertThat(loaded.orgSecretRecord(secrets, "my-org", "PAT"))
				.isEqualTo(new DriftyState.SecretRecord("t", "org"));
		assertThat(loaded.orgSecretRecord(SecretStore.ACTIONS, "my-org", "PAT"))
				.isNull();
		var record = loaded.secretRecord(
				secrets,
				new RepoRef("owner", "repo"),
				"NPM_TOKEN"
		);
		assertThat(record.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(record.valueHash()).isEqualTo(state.hash("value"));
		assertThat(
				loaded.actionSecretRecord(
						new RepoRef("owner", "repo"),
						"NPM_TOKEN"
				)
		).isNull();
	}

	/**
	 * A section this drifty has never heard of belongs to a newer one, and the
	 * baselines in it are truth nobody can recover: dropping them on save makes
	 * the newer drifty push every secret again and stop deleting its own.
	 */
	@Test
	void save_keepsWhatANewerDriftyWrote(@TempDir Path dir) throws Exception {
		var path = dir.resolve("drifty-state.json");
		Files.writeString(path, """
				{
				  "version": 1,
				  "salt": "abcd",
				  "repositories": {
				    "owner/repo": {
				      "action_secrets": {},
				      "codespaces_secrets": {
				        "PAT": {"updated_at": "t1", "value_hash": "h1"}
				      }
				    }
				  },
				  "organizations": {
				    "my-org": {
				      "dependabot_secrets": {
				        "PAT": {"updated_at": "t2", "value_hash": "h2"}
				      }
				    }
				  },
				  "enterprises": {"acme": {"seats": 3}}
				}
				""");
		var state = store.load(path);
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"t",
				state.hash("v")
		);

		store.save(path, state);

		var json = new ObjectMapper().readTree(path.toFile());
		assertThat(
				json.at(
						"/repositories/owner~1repo/codespaces_secrets/PAT/updated_at"
				).asText()
		).isEqualTo("t1");
		assertThat(
				json.at(
						"/organizations/my-org/dependabot_secrets/PAT/value_hash"
				).asText()
		).isEqualTo("h2");
		assertThat(json.at("/enterprises/acme/seats").asInt()).isEqualTo(3);
		assertThat(
				json.at("/repositories/owner~1repo/action_secrets/PAT")
						.isObject()
		).isTrue();
	}

	@Test
	void save_thenLoad_persistsSalt(@TempDir Path dir) throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		String hashed = state.hash("value");
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				hashed
		);
		store.save(path, state);

		var loaded = store.load(path);

		assertThat(loaded.hash("value")).isEqualTo(hashed);
	}

	/**
	 * Round-tripped here for the reason the secret records are: the native
	 * image's reflection metadata comes from what the suite traces, so a field
	 * no test serialises is missing from the shipped binary.
	 */
	@Test
	void save_thenLoad_roundTripsCacheEntries(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.store(
				"/repos/owner/repo",
				"\"v1\"",
				"{\"name\":\"repo\"}",
				"<https://api.github.com/x?page=2>; rel=\"last\""
		);
		store.save(path, state);

		var loaded = store.load(path);

		var entry = loaded.lookup("/repos/owner/repo");
		assertThat(entry.etag()).isEqualTo("\"v1\"");
		assertThat(entry.body()).isEqualTo("{\"name\":\"repo\"}");
		assertThat(entry.link())
				.isEqualTo("<https://api.github.com/x?page=2>; rel=\"last\"");
	}

	/**
	 * A cache is worth writing down on its own. Before this, a run that
	 * recorded no secret wrote no file — and a cache that is never saved is
	 * never a cache.
	 */
	@Test
	void save_writesTheFile_whenOnlyTheCacheHasAnything(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.store("/repos/owner/repo", "\"v1\"", "{}", null);

		store.save(path, state);

		assertThat(path).exists();
	}

	/**
	 * An entry costs about 1.5 KB and evicting one costs a charged request, so
	 * the window is set by what is worth remembering rather than by file size.
	 * A repository checked twice a year keeps its entry.
	 */
	@Test
	void save_dropsCacheEntriesNoRunHasConfirmedForHalfAYear(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.store("/repos/owner/fresh", "\"f\"", "{}", null);
		state.store("/repos/owner/stale", "\"s\"", "{}", null);
		state.cache.put(
				"/repos/owner/stale",
				new DriftyState.CacheEntry(
						"\"s\"",
						"{}",
						null,
						LocalDate.now().minusDays(181).toString()
				)
		);

		store.save(path, state);
		var loaded = store.load(path);

		assertThat(loaded.lookup("/repos/owner/fresh")).isNotNull();
		assertThat(loaded.lookup("/repos/owner/stale")).isNull();
	}

	/** A date drifty cannot read is an entry it cannot trust to age out. */
	@Test
	void save_dropsACacheEntryWhoseDateIsUnreadable(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.store("/repos/owner/keep", "\"k\"", "{}", null);
		state.cache.put(
				"/repos/owner/broken",
				new DriftyState.CacheEntry("\"b\"", "{}", null, "not-a-date")
		);

		store.save(path, state);

		assertThat(store.load(path).lookup("/repos/owner/broken")).isNull();
	}

	/**
	 * {@code save} writes the new content to a sibling temp file and moves it
	 * over the target, rather than truncating the target in place — a crash
	 * between the two would otherwise leave a state file Jackson cannot parse
	 * and no secret baseline recoverable. A leftover temp file from that naming
	 * convention is what the next successful save has to consume, not leave
	 * behind.
	 */
	@Test
	void save_writesThroughATempFileAndLeavesNoneBehind(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		var tmp = dir.resolve("drifty-state.json.tmp");
		Files.writeString(tmp, "stale");
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"PAT",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);

		store.save(path, state);

		assertThat(tmp).doesNotExist();
	}

	/**
	 * A load failure otherwise surfaces as a bare Jackson stack trace, which
	 * says nothing about where the file is or what to do about it — see the
	 * version-mismatch message just above for the voice this matches.
	 */
	@Test
	void load_namesThePathAndSaysDeletingItCostsOneUncachedRun(
			@TempDir Path dir
	) throws Exception {
		var path = dir.resolve("drifty-state.json");
		Files.writeString(path, "{ not valid json");

		assertThatThrownBy(() -> store.load(path))
				.isInstanceOf(IOException.class)
				.hasMessageContaining(path.toString())
				.hasMessageContaining("delete");
	}

	/** GitHub puts it in every answer that has a private repository. */
	@ParameterizedTest
	@ValueSource(
			strings = { "{\"id\":1,\"temp_clone_token\":\"%s\",\"name\":\"a\"}",
					"[{\"temp_clone_token\" : \"%s\"},{\"temp_clone_token\":\"%s\"}]",
					"{\"parent\":{\"id\":1,\"temp_clone_token\":\"%s\"}}",
					"{\"temp_clone_token\":\"\\\"%s\\\\\"}" }
	)
	void save_leavesOutTheTokenToCloneARepository(
			String answer,
			@TempDir Path dir
	) throws Exception {
		var path = dir.resolve("drifty-state.json");
		var state = new DriftyState();
		state.store(
				"/user/repos",
				"W/\"abc\"",
				answer.replace("%s", "AAAA"),
				"l"
		);

		store.save(path, state);

		assertThat(Files.readString(path)).doesNotContain("AAAA");
		var entry = store.load(path).lookup("/user/repos");
		assertThat(entry.etag()).isEqualTo("W/\"abc\"");
		assertThat(entry.link()).isEqualTo("l");
		var expected = JSON.readTree(answer);
		expected.findParents("temp_clone_token")
				.forEach(
						parent -> ((ObjectNode) parent)
								.putNull("temp_clone_token")
				);
		assertThat(JSON.readTree(entry.body())).isEqualTo(expected);
	}

	/** A repository's description may say anything. */
	@Test
	void save_keepsTextThatOnlyLooksLikeTheToken(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		String body = JSON.writeValueAsString(
				Map.of("description", "\"temp_clone_token\":\"AAAA\"")
		);
		var state = new DriftyState();
		state.store("/repos/o/r", "e", body, null);

		store.save(path, state);

		assertThat(store.load(path).lookup("/repos/o/r").body())
				.isEqualTo(body);
	}

	@Test
	void aTokenAnOlderVersionStoredIsGoneAfterOneRun(@TempDir Path dir)
			throws Exception {
		var path = dir.resolve("drifty-state.json");
		Files.writeString(path, """
				{
				  "version": 1,
				  "cache": {
				    "/repos/o/r": {
				      "etag": "e",
				      "body": "{\\"temp_clone_token\\":\\"AAAA\\"}",
				      "last_validated": "%s"
				    }
				  }
				}
				""".formatted(LocalDate.now()));

		store.save(path, store.load(path));

		assertThat(Files.readString(path)).doesNotContain("AAAA")
				.contains("/repos/o/r");
	}

	/** The value of one is compared, so it has to stay as GitHub gave it. */
	@Test
	void aLoginInAWebhooksAddressIsStoredAsItIs() {
		String body = "{\"config\":{\"url\":\"https://bot:pw@x.example\"}}";
		var state = new DriftyState();

		state.store("/orgs/acme/hooks", "e", body, null);

		assertThat(state.lookup("/orgs/acme/hooks").body()).isEqualTo(body);
	}

	@Test
	void anUnreadableAnswerAboutPrivateRegistriesIsNotStored() {
		var state = new DriftyState();

		state.store("/orgs/acme/private-registries/X", "e", "{\"url", null);

		assertThat(state.isEmpty()).isTrue();
	}

}
