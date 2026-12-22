/*******************************************************************************
 * Copyright (c) 2021 Thomas Wolf <thomas.wolf@paranor.ch> and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.core.internal.hosts;

import java.net.URISyntaxException;
import java.text.MessageFormat;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.egit.core.GitCorePreferences;
import org.eclipse.egit.core.internal.CoreText;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.util.StringUtils;

/**
 * Provides {@link ServerType}s and utilities for detecting git server types
 * from {@link RemoteConfig}s.
 */
public final class GitHosts {

	private static final String GITHUB_ID = "github"; //$NON-NLS-1$

	private static final String GITLAB_ID = "gitlab"; //$NON-NLS-1$

	private static final String GITEA_ID = "gitea"; //$NON-NLS-1$

	private static final String GITHUB_HOST = "github.com"; //$NON-NLS-1$

	private static final String GITHUB_API = "https://api.github.com"; //$NON-NLS-1$

	private static final Pattern DIGITS = Pattern.compile("\\d+"); //$NON-NLS-1$

	private static final Map<String, Collection<Pattern>> DEFAULT_URIS = new ConcurrentHashMap<>();

	private static volatile Map<String, Collection<Pattern>> CUSTOM_URIS = new ConcurrentHashMap<>();

	private static Pattern remote(String hosts) {
		return Pattern
				.compile("(?:(?:https?|ssh)://)?(?:[^@:/]+(?::[^@:/]*)?@)?(?:" //$NON-NLS-1$
						+ hosts + ")[:/].*"); //$NON-NLS-1$
	}

	static {
		addServerPattern(DEFAULT_URIS, GITHUB_ID, remote("github\\.com")); //$NON-NLS-1$

		// gitlab.com, but also gitlab.eclipse.org or gitlab.gnome.org etc.
		addServerPattern(DEFAULT_URIS, GITLAB_ID,
				remote("gitlab(?:\\.[^.:/]+)?\\.(?:com|org)")); //$NON-NLS-1$

		addServerPattern(DEFAULT_URIS, GITEA_ID, remote("gitea\\.com")); //$NON-NLS-1$
	}

	private GitHosts() {
		// No instantiation
	}

	/**
	 * A reference to a branch on a git host: the {@link ServerType} the
	 * reference was parsed as, an {@code owner} (user, group, or nested group
	 * path) and a branch name.
	 */
	public static final class BranchRef {

		private final ServerType serverType;

		private final String owner;

		private final String branchName;

		/**
		 * @param serverType
		 *            the {@link ServerType} this reference was parsed as; must
		 *            not be {@code null}
		 * @param owner
		 *            user, group or nested group path; must not be {@code null}
		 * @param branchName
		 *            branch name without any host prefix; must not be
		 *            {@code null}
		 */
		public BranchRef(ServerType serverType, String owner,
				String branchName) {
			this.serverType = serverType;
			this.owner = owner;
			this.branchName = branchName;
		}

		/** @return the {@link ServerType} the reference was parsed as */
		public ServerType getServerType() {
			return serverType;
		}

		/** @return the owner (user, group, or nested group path) */
		public String getOwner() {
			return owner;
		}

		/** @return the branch name */
		public String getBranchName() {
			return branchName;
		}
	}

	/**
	 * A {@link ServerType} encapsulates some characteristics of certain git
	 * server types.
	 */
	public enum ServerType {

		/** A {@link ServerType} describing GitHub git servers. */
		GITHUB(GITHUB_ID, "refs/pull/", "/head", //$NON-NLS-1$ //$NON-NLS-2$
				"https?://.*/pull/(\\d+)(?:[/?#].*)?", //$NON-NLS-1$
				"https?://[^/]+/(?<owner>[^/]+)/[^/]+/tree/(?<branch>[^?#]+?)/?(?:[?#].*)?", //$NON-NLS-1$
				"(?<owner>[A-Za-z0-9][A-Za-z0-9._-]*):(?<branch>\\S+)") { //$NON-NLS-1$

			@Override
			String apiUrl(String base, String host, String path, int segments,
					long changeId) {
				if (segments != 2) {
					return null;
				}
				String api = host.equalsIgnoreCase(GITHUB_HOST) ? GITHUB_API
						: base + "/api/v3"; //$NON-NLS-1$
				return api + "/repos/" + path + "/pulls/" + changeId; //$NON-NLS-1$ //$NON-NLS-2$
			}
		},

		/** A {@link ServerType} describing GitLab git servers. */
		GITLAB(GITLAB_ID, "refs/merge-requests/", "/head", //$NON-NLS-1$ //$NON-NLS-2$
				"https?://.*/merge_requests/(\\d+)(?:[/?#].*)?", //$NON-NLS-1$
				"https?://[^/]+/(?<owner>.+?)/[^/]+/-/tree/(?<branch>[^?#]+?)/?(?:[?#].*)?", //$NON-NLS-1$
				"(?<owner>[A-Za-z0-9][A-Za-z0-9._/-]*?)/[A-Za-z0-9][A-Za-z0-9._-]*:(?<branch>\\S+)") { //$NON-NLS-1$

			@Override
			String apiUrl(String base, String host, String path, int segments,
					long changeId) {
				if (segments < 2) {
					return null;
				}
				// The API takes the namespaced project path as one encoded
				// segment; the other characters of the path need no encoding.
				return base + "/api/v4/projects/" + path.replace("/", "%2F") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
						+ "/merge_requests/" + changeId; //$NON-NLS-1$
			}

			@Override
			String[] sourceBranchPath() {
				return new String[] { "source_branch" }; //$NON-NLS-1$
			}

			@Override
			String[][] sourceRepositoryUrlPaths() {
				// Merge requests only carry the source project's id
				return new String[0][];
			}

			@Override
			String[] sourceCommitPath() {
				return new String[] { "sha" }; //$NON-NLS-1$
			}

			@Override
			String[] maintainerCanModifyPath() {
				return new String[] { "allow_collaboration" }; //$NON-NLS-1$
			}

			@Override
			String openState() {
				return "opened"; //$NON-NLS-1$
			}

			@Override
			boolean usesBearerToken() {
				return true;
			}
		},

		/** A {@link ServerType} describing self-hosted Gitea git servers. */
		GITEA(GITEA_ID, "refs/pull/", "/head", //$NON-NLS-1$ //$NON-NLS-2$
				"https?://.*/pulls/(\\d+)(?:[/?#].*)?", //$NON-NLS-1$
				"https?://[^/]+/(?<owner>[^/]+)/[^/]+/src/branch/(?<branch>[^?#]+?)/?(?:[?#].*)?", //$NON-NLS-1$
				"(?<owner>[A-Za-z0-9][A-Za-z0-9._-]*):(?<branch>\\S+)") { //$NON-NLS-1$

			@Override
			String apiUrl(String base, String host, String path, int segments,
					long changeId) {
				if (segments != 2) {
					return null;
				}
				return base + "/api/v1/repos/" + path + "/pulls/" + changeId; //$NON-NLS-1$ //$NON-NLS-2$
			}

			@Override
			String[] maintainerCanModifyPath() {
				return new String[] { "allow_maintainer_edit" }; //$NON-NLS-1$
			}
		};

		/** Constant indicating "no change ID". */
		public static final long NO_CHANGE_ID = -1;

		private final String id;

		private final String refPrefix;

		private final String refSuffix;

		private final Pattern urlPattern;

		private final Pattern refPattern;

		private final Pattern inputPattern;

		private final Pattern branchUrlPattern;

		private final Pattern branchTextPattern;

		private ServerType(String id, String refPrefix, String refSuffix,
				String webUrl, String branchUrl, String branchText) {
			this.id = id;
			this.refPrefix = refPrefix;
			this.refSuffix = refSuffix;
			refPattern = refSuffix != null
					? Pattern.compile(refPrefix + "(\\d+)" + refSuffix) //$NON-NLS-1$
					: Pattern.compile(refPrefix + "(\\d+)"); //$NON-NLS-1$
			inputPattern = refSuffix != null
					? Pattern
							.compile(refPrefix + "(\\d+)(?:" + refSuffix + ")?") //$NON-NLS-1$ //$NON-NLS-2$
					: refPattern;
			urlPattern = Pattern.compile(webUrl);
			branchUrlPattern = branchUrl == null ? null
					: Pattern.compile(branchUrl);
			branchTextPattern = branchText == null ? null
					: Pattern.compile(branchText);
		}

		/**
		 * Builds the REST API URL of a change.
		 *
		 * @param base
		 *            scheme, host and port of the server
		 * @param host
		 *            host of the server
		 * @param path
		 *            repository path without leading or trailing slash, made
		 *            up of {@code segments} validated segments
		 * @param segments
		 *            number of segments in {@code path}
		 * @param changeId
		 *            number of the change
		 * @return the URL, or {@code null} if {@code path} is not a repository
		 *         path on a server of this type
		 */
		abstract String apiUrl(String base, String host, String path,
				int segments, long changeId);

		/**
		 * Retrieves the keys leading to the source branch in the REST API
		 * response for a change.
		 *
		 * @return the keys, outermost first
		 */
		String[] sourceBranchPath() {
			return new String[] { "head", "ref" }; //$NON-NLS-1$ //$NON-NLS-2$
		}

		/**
		 * Retrieves the key paths leading to the clone URLs of the source
		 * repository in the REST API response for a change.
		 *
		 * @return the key paths, each outermost first
		 */
		String[][] sourceRepositoryUrlPaths() {
			return new String[][] {
					{ "head", "repo", "clone_url" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					{ "head", "repo", "ssh_url" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}

		/**
		 * Retrieves the keys leading to the commit ID the source branch points
		 * to in the REST API response for a change.
		 *
		 * @return the keys, outermost first
		 */
		String[] sourceCommitPath() {
			return new String[] { "head", "sha" }; //$NON-NLS-1$ //$NON-NLS-2$
		}

		/**
		 * Retrieves the keys leading to the flag telling whether maintainers of
		 * the target repository may push to the source branch. Hosts report
		 * {@code false} for changes from a branch of the target repository
		 * itself, where the flag does not apply.
		 *
		 * @return the keys, outermost first
		 */
		String[] maintainerCanModifyPath() {
			return new String[] { "maintainer_can_modify" }; //$NON-NLS-1$
		}

		/**
		 * Retrieves the value of the "state" field of an open change.
		 *
		 * @return the state value
		 */
		String openState() {
			return "open"; //$NON-NLS-1$
		}

		/**
		 * Tells whether the REST API expects a token as bearer instead of
		 * basic authorization.
		 *
		 * @return whether to send a bearer token
		 */
		boolean usesBearerToken() {
			return false;
		}

		/**
		 * Returns an internal ID for this {@link ServerType}.
		 *
		 * @return the internal ID
		 */
		public String getId() {
			return id;
		}

		/**
		 * Determines whether a remote URI looks like an URI for a host of this
		 * {@link ServerType}.
		 *
		 * @param uri
		 *            to check
		 * @return {@code true} if the URI most likely refers to a git server of
		 *         this {@link ServerType}, {@code false} otherwise
		 */
		public boolean uriMatches(String uri) {
			return matches(DEFAULT_URIS.get(this.getId()), uri)
					|| matches(CUSTOM_URIS.get(this.getId()), uri);
		}

		private boolean matches(Collection<Pattern> patterns, String uri) {
			return patterns != null && patterns.stream()
					.anyMatch(p -> p.matcher(uri).matches());
		}

		/**
		 * Determines a change ID from a git ref.
		 *
		 * @param ref
		 *            to extract the change ID from
		 * @return the change ID, or {@link #NO_CHANGE_ID} if none can be
		 *         determined
		 */
		public long fromRef(String ref) {
			try {
				if (ref == null) {
					return NO_CHANGE_ID;
				}
				Matcher m = refPattern.matcher(ref);
				if (!m.matches() || m.group(1) == null) {
					return NO_CHANGE_ID;
				}
				return Long.parseLong(m.group(1));
			} catch (NumberFormatException | IndexOutOfBoundsException e) {
				// if we can't parse this, just return null
				return NO_CHANGE_ID;
			}
		}

		/**
		 * Determines a change ID from a general string.
		 *
		 * @param input
		 *            to find the change ID in
		 * @return the change ID, or {@link #NO_CHANGE_ID} if no change ID can
		 *         be determined
		 */
		public long fromString(String input) {
			if (input == null) {
				return NO_CHANGE_ID;
			}
			try {
				Matcher matcher = urlPattern.matcher(input);
				if (matcher.matches()) {
					return Long.parseLong(matcher.group(1));
				}
				matcher = inputPattern.matcher(input);
				if (matcher.matches()) {
					return Long.parseLong(matcher.group(1));
				}
				matcher = DIGITS.matcher(input);
				if (matcher.matches()) {
					return Long.parseLong(input);
				}
			} catch (NumberFormatException e) {
				// Numerical overflow?
			}
			return NO_CHANGE_ID;
		}

		/**
		 * Creates a git ref for fetching the the change with the given change
		 * ID.
		 *
		 * @param changeId
		 *            to fetch
		 * @return the git ref, or {@code null} if {@code changeId < 0}
		 */
		public String toFetchRef(long changeId) {
			if (changeId < 0) {
				return null;
			}
			return refSuffix == null ? refPrefix + changeId
					: refPrefix + changeId + refSuffix;
		}

		/**
		 * Retrieves the ref prefix for change refs.
		 *
		 * @return the prefix
		 */
		public String getRefPrefix() {
			return refPrefix;
		}

		/**
		 * Tries to parse a web URL that refers to a branch on a host of this
		 * {@link ServerType}.
		 *
		 * @param input
		 *            text to parse; may be {@code null}
		 * @return a {@link BranchRef} with the owner and branch extracted from
		 *         the URL, or {@code null} if {@code input} is not a branch URL
		 *         for this server type
		 */
		public BranchRef parseBranchUrl(String input) {
			return matchBranch(this, branchUrlPattern, input);
		}

		/**
		 * Tries to parse a shorthand textual reference to a branch on a host of
		 * this {@link ServerType} (for example "{@code owner:branch}" on
		 * GitHub, or "{@code group/repo:branch}" on GitLab).
		 *
		 * @param input
		 *            text to parse; may be {@code null}
		 * @return a {@link BranchRef} with the owner and branch extracted from
		 *         the text, or {@code null} if {@code input} is not a shorthand
		 *         for this server type
		 */
		public BranchRef parseBranchText(String input) {
			return matchBranch(this, branchTextPattern, input);
		}

		private static BranchRef matchBranch(ServerType serverType,
				Pattern pattern, String input) {
			if (pattern == null || input == null) {
				return null;
			}
			Matcher m = pattern.matcher(input);
			if (m.matches()) {
				return new BranchRef(serverType, m.group("owner"), //$NON-NLS-1$
						m.group("branch")); //$NON-NLS-1$
			}
			return null;
		}
	}

	/**
	 * Tells whether the argument looks like a {@link RemoteConfig} for an
	 * upstream repository of a given {@link ServerType}.
	 *
	 * @param rc
	 *            {@link RemoteConfig} to check
	 * @param server
	 *            {@link ServerType} to check
	 * @return {@code true} if {@code rc} is a {@link RemoteConfig} with an
	 *         upstream URI matching the given {@link ServerType},
	 *         {@code false} otherwise
	 */
	public static boolean isServerConfig(RemoteConfig rc, ServerType server) {
		List<URIish> fetch = rc.getURIs();
		return !fetch.isEmpty()
				&& server.uriMatches(fetch.get(0).toPrivateString());
	}

	/**
	 * Tells whether the {@link Config} has any {@link RemoteConfig}s for a
	 * given {@link ServerType}.
	 *
	 * @param config
	 *            {@link Config} to check
	 * @param server
	 *            {@link ServerType} to test for
	 * @return {@code true} if there is at least one GitHub
	 *         {@link RemoteConfig}, {@code false} otherwise
	 * @throws URISyntaxException
	 *             if the {@link Config} is invalid
	 */
	public static boolean hasServerConfig(Config config, ServerType server)
			throws URISyntaxException {
		return RemoteConfig.getAllRemoteConfigs(config).stream()
				.anyMatch(rc -> isServerConfig(rc, server));
	}

	/**
	 * Retrieves all {@link RemoteConfig}s for the given {@link ServerType} from
	 * the {@link Config}.
	 *
	 * @param config
	 *            {@link Config} to extract the {@link RemoteConfig}s from
	 * @param server
	 *            {@link ServerType} to test for
	 * @return the {@link RemoteConfig}s for the given {@link ServerType}, empty
	 *         if there are none
	 * @throws URISyntaxException
	 *             if the {@link Config} is invalid
	 */
	public static Collection<RemoteConfig> getServerConfigs(Config config,
			ServerType server) throws URISyntaxException {
		return RemoteConfig.getAllRemoteConfigs(config).stream()
				.filter(rc -> isServerConfig(rc, server))
				.collect(Collectors.toList());
	}

	/**
	 * Loads custom URI mappings from Eclipse preferences and installs them.
	 *
	 * @param preferences
	 *            to load the data from
	 */
	public static void loadFromPreferences(IEclipsePreferences preferences) {
		String data = preferences.get(GitCorePreferences.core_gitServers, null);
		if (StringUtils.isEmptyOrNull(data)) {
			CUSTOM_URIS.clear();
			return;
		}
		Map<String, Collection<Pattern>> newData = new ConcurrentHashMap<>();
		loadFromPreferences(data, (s, p) -> {
			addServerPattern(newData, GitHosts.ServerType.valueOf(s).getId(),
					remote(p));
		});
		CUSTOM_URIS = newData;
	}

	/**
	 * Loads custom URI mappings from Eclipse preferences and hands the value
	 * pairs off to the given consumer.
	 *
	 * @param preferenceData
	 *            to load the data from
	 * @param consumer
	 *            to process the value pairs
	 */
	public static void loadFromPreferences(String preferenceData,
			BiConsumer<String, String> consumer) {
		if (StringUtils.isEmptyOrNull(preferenceData)) {
			return;
		}
		String[] lines = preferenceData.split("\n"); //$NON-NLS-1$
		for (String line : lines) {
			if (StringUtils.isEmptyOrNull(line)) {
				continue;
			}
			String[] parts = line.split("\t", 2); //$NON-NLS-1$
			if (parts.length != 2) {
				continue;
			}
			try {
				GitHosts.ServerType.valueOf(parts[0]);
				String hostPattern = parts[1];
				if (StringUtils.isEmptyOrNull(hostPattern)) {
					continue;
				}
				Pattern.compile(hostPattern);
				consumer.accept(parts[0], hostPattern);
			} catch (IllegalArgumentException e) {
				ILog.of(GitHosts.class).error(MessageFormat.format(
						CoreText.GitHosts_invalidPreference,
						GitCorePreferences.core_gitServers, line), e);
			}
		}
	}

	private static void addServerPattern(
			Map<String, Collection<Pattern>> collection, String id,
			Pattern uriPattern) {
		if (uriPattern != null) {
			collection.computeIfAbsent(id, key -> new CopyOnWriteArrayList<>())
					.add(uriPattern);
		}
	}
}
