package io.github.arlol.githubcheck.export;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import io.github.arlol.githubcheck.actual.ActualLargerRunner;
import io.github.arlol.githubcheck.pkl.Drifty;

/** The larger runners of an organization, each whole. */
final class LargerRunnerExporter {

	private LargerRunnerExporter() {
	}

	static Optional<PklNode.Member> mapping(List<ActualLargerRunner> runners) {
		return Fields.mapping(
				"largerRunners",
				runners.stream()
						.filter(runner -> !runner.isBeingDeleted())
						.sorted(Comparator.comparing(ActualLargerRunner::name))
						.map(LargerRunnerExporter::runner)
						.toList()
		);
	}

	private static PklNode.Member runner(ActualLargerRunner runner) {
		return new PklNode.Field(
				runner.name(),
				new PklNode.Obj(
						Fields.members(
								Fields.required("image", runner.image()),
								Fields.field(
										"imageSource",
										runner.imageSource(),
										Drifty.LargerRunnerImageSource.GITHUB
												.toString()
								),
								Fields.field(
										"imageVersion",
										runner.imageVersion(),
										(String) null
								),
								Fields.required("size", runner.size()),
								Fields.required("group", runner.group()),
								Fields.required(
										"maximumRunners",
										runner.maximumRunners()
								),
								Fields.whenOn(
										"staticIp",
										runner.staticIp(),
										null
								)
						)
				)
		);
	}

}
