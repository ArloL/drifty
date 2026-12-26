package io.github.arlol.githubcheck.actual;

import java.util.HashSet;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * A larger GitHub-hosted runner of an organization. Whatever GitHub's answer
 * leaves out is null.
 *
 * @param image        the id of the image
 * @param imageVersion null for any but a custom image, where it means nothing
 * @param group        the name of its runner group
 */
public record ActualLargerRunner(
		long id,
		String name,
		String status,
		@Nullable String image,
		@Nullable String imageSource,
		@Nullable String imageVersion,
		@Nullable String size,
		@Nullable Long groupId,
		@Nullable String group,
		@Nullable Long maximumRunners,
		boolean staticIp
) {

	/** Still listed, though GitHub is about to remove it. */
	public boolean isBeingDeleted() {
		return "Deleting".equals(status);
	}

	/** Why no config can declare all of them, or null. */
	public static @Nullable String undeclarable(
			List<ActualLargerRunner> runners
	) {
		var seen = new HashSet<String>();
		for (ActualLargerRunner runner : runners) {
			if (!seen.add(runner.name())) {
				return "there are two larger runners named " + runner.name();
			}
			if (runner.image() == null || runner.imageSource() == null
					|| runner.size() == null || runner.group() == null
					|| runner.maximumRunners() == null
					|| "custom".equals(runner.imageSource())
							&& runner.imageVersion() == null) {
				return "GitHub does not show the image, size, group or maximum of the larger runner "
						+ runner.name();
			}
		}
		return null;
	}

}
