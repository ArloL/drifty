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
	), @JsonSubTypes.Type(value = ActionsRule.RestrictActionsActors.class, name = "restrict_actions_actors"), @JsonSubTypes.Type(value = ActionsRule.RequireLockfile.class, name = "require_lockfile") }
)
public sealed interface ActionsRule permits ActionsRule.RestrictActionEvents,
		ActionsRule.RestrictActionsActors, ActionsRule.RequireLockfile,
		ActionsRule.Unknown {

	record RestrictActionEvents(
			Parameters parameters
	) implements ActionsRule {

		public record Parameters(
				@JsonProperty(required = true) List<String> allowedEvents
		) {

			public Parameters {
				allowedEvents = allowedEvents == null ? List.of()
						: List.copyOf(allowedEvents);
			}

		}

	}

	/** Only an organization's policy can have it in a config. */
	record RestrictActionsActors(
			Parameters parameters
	) implements ActionsRule {

		public static final String TYPE = "restrict_actions_actors";

		public record Parameters(
				@JsonProperty(required = true) List<Actor> allowedActors
		) {

			public Parameters {
				allowedActors = allowedActors == null ? List.of()
						: List.copyOf(allowedActors);
			}

		}

		/**
		 * @param type text, so that a kind drifty does not know can be named
		 */
		public record Actor(
				@JsonProperty(required = true) Long id,
				@JsonProperty(required = true) String type
		) {
		}

	}

	record RequireLockfile(
	) implements ActionsRule {
	}

	record Unknown(
			@JsonProperty("type") @Nullable String rawType
	) implements ActionsRule {
	}

}
