package io.github.arlol.githubcheck.client;

import java.util.Arrays;

/**
 * An exception nobody expected while drifty worked on one entry. Not GitHub's
 * doing, but one of these all the same, so that everything prepared for a
 * failed read ends the entry with it and not the run.
 */
public class DriftyFaultException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	private static final String PACKAGE = "io.github.arlol.githubcheck";

	public DriftyFaultException(Throwable cause) {
		super(message(cause), cause);
	}

	/** What the report says about {@code failure}, expected or not. */
	public static String message(Throwable failure) {
		if (failure instanceof GitHubApiException) {
			return String.valueOf(failure.getMessage());
		}
		return "this is a fault in drifty, please report it: " + failure
				+ Arrays.stream(failure.getStackTrace())
						.filter(at -> at.getClassName().startsWith(PACKAGE))
						.findFirst()
						.map(at -> " at " + at)
						.orElse("");
	}

}
