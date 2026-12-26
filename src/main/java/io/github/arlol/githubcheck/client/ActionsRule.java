package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/** A rule of an Actions policy. */
@JsonTypeInfo(
		use = JsonTypeInfo.Id.NAME,
		property = "type",
		defaultImpl = ActionsRule.Unknown.class,
		visible = true
)
@JsonSubTypes(
	{ @JsonSubTypes.Type(
			value = ActionsRule.RestrictActionEvents.class,
			name = "restrict_action_events"
	), @JsonSubTypes.Type(value = ActionsRule.RequireLockfile.class, name = "require_lockfile") }
)
public sealed interface ActionsRule permits ActionsRule.RestrictActionEvents,
		ActionsRule.RequireLockfile, ActionsRule.Unknown {

	record RestrictActionEvents(
			Parameters parameters
	) implements ActionsRule {

		public record Parameters(
				List<String> allowedEvents
		) {

			public Parameters {
				allowedEvents = allowedEvents == null ? List.of()
						: List.copyOf(allowedEvents);
			}

		}

	}

	record RequireLockfile(
	) implements ActionsRule {
	}

	/** Actors as well, which a config cannot name. */
	record Unknown(
			@JsonProperty("type") @Nullable String rawType
	) implements ActionsRule {
	}

}
