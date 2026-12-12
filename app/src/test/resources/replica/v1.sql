CREATE TABLE library (id BLOB, name TEXT, kind TEXT, PRIMARY KEY (id));
CREATE TABLE item (id BLOB, library_id BLOB, parent_id BLOB, kind TEXT, parsed_title TEXT, parsed_year INTEGER, season_number INTEGER, episode_number INTEGER, disc_number INTEGER, track_number INTEGER, artist_id BLOB, sort_title TEXT, added_at INTEGER, audience TEXT, explicit INTEGER, kids_content INTEGER, shown_audience TEXT, PRIMARY KEY (id));
CREATE TABLE item_metadata (item_id BLOB, source TEXT, provider TEXT, provider_id INTEGER, status TEXT, title TEXT, overview TEXT, release_date TEXT, runtime_minutes INTEGER, content_rating TEXT, external_id TEXT, published_at INTEGER, poster_path TEXT, backdrop_path TEXT, fetched_at INTEGER, retry_at INTEGER, PRIMARY KEY (item_id, source));
CREATE TABLE item_genre (item_id BLOB, genre_id BLOB, source TEXT, PRIMARY KEY (item_id, genre_id, source));
CREATE TABLE genre (id BLOB, name TEXT COLLATE NOCASE, tmdb_id INTEGER, PRIMARY KEY (id));
CREATE TABLE person (id BLOB, tmdb_id INTEGER, name TEXT, profile_path TEXT, headshot_url TEXT, PRIMARY KEY (id));
CREATE TABLE credit (id BLOB, item_id BLOB, person_id BLOB, kind TEXT, character TEXT, job TEXT, department TEXT, position INTEGER, PRIMARY KEY (id));
CREATE TABLE item_keyword (item_id BLOB, keyword_id INTEGER, PRIMARY KEY (item_id, keyword_id));
CREATE TABLE edition (id BLOB, item_id BLOB, tag TEXT, runtime_ms INTEGER, PRIMARY KEY (id));
CREATE TABLE edition_file (edition_id BLOB, media_file_id BLOB, PRIMARY KEY (edition_id, media_file_id));
CREATE TABLE media_file (id BLOB, size_bytes INTEGER, container TEXT, duration_ms INTEGER, bitrate INTEGER, missing_at INTEGER, PRIMARY KEY (id));
CREATE TABLE track (id BLOB, media_file_id BLOB, stream_index INTEGER, kind TEXT, codec TEXT, profile TEXT, level INTEGER, language TEXT, title TEXT, is_default INTEGER, is_forced INTEGER, bitrate INTEGER, width INTEGER, height INTEGER, frame_rate REAL, bit_depth INTEGER, pixel_format TEXT, color_primaries TEXT, color_transfer TEXT, hdr_format TEXT, channels INTEGER, channel_layout TEXT, sample_rate INTEGER, subtitle_is_text INTEGER, PRIMARY KEY (id));
CREATE TABLE chapter (id BLOB, media_file_id BLOB, position INTEGER, start_ms INTEGER, end_ms INTEGER, title TEXT, PRIMARY KEY (id));
CREATE TABLE occasion (id BLOB, name TEXT COLLATE NOCASE, holiday TEXT, month INTEGER, day INTEGER, days_before INTEGER, days_after INTEGER, color1 TEXT, color2 TEXT, color3 TEXT, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, wash_strength INTEGER, wash_brightness INTEGER, wash_sharpness INTEGER, wash_reach INTEGER, PRIMARY KEY (id));
CREATE TABLE occasion_keyword (occasion_id BLOB, keyword_id INTEGER, PRIMARY KEY (occasion_id, keyword_id));
CREATE TABLE occasion_item (occasion_id BLOB, item_id BLOB, PRIMARY KEY (occasion_id, item_id));
CREATE TABLE occasion_exclusion (occasion_id BLOB, item_id BLOB, PRIMARY KEY (occasion_id, item_id));
CREATE TABLE occasion_phrase (occasion_id BLOB, phrase TEXT COLLATE NOCASE, PRIMARY KEY (occasion_id, phrase));
CREATE TABLE server_info (id INTEGER, name TEXT, metadata_source TEXT, metadata_mode TEXT, PRIMARY KEY (id));
CREATE TABLE collection (id BLOB, tmdb_id INTEGER, name TEXT, overview TEXT, poster_path TEXT, backdrop_path TEXT, created_at INTEGER, modified_at INTEGER, PRIMARY KEY (id));
CREATE TABLE collection_movie (collection_id BLOB, item_id BLOB, PRIMARY KEY (collection_id, item_id));
CREATE TABLE household (id BLOB, name TEXT, adult_id BLOB, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, PRIMARY KEY (id));
CREATE TABLE account (id BLOB, kind TEXT, email TEXT COLLATE NOCASE, name TEXT, is_admin INTEGER, household_id BLOB, birthday TEXT, filter_mode TEXT, movie_ceiling TEXT, tv_ceiling TEXT, revoked_at INTEGER, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, hide_kids_content INTEGER, color TEXT, no_autoplay INTEGER, skip_forward_seconds INTEGER, skip_back_seconds INTEGER, audio_language TEXT, subtitle_language TEXT, has_pin, pending, PRIMARY KEY (id));
CREATE TABLE account_card (id BLOB, name TEXT, kind TEXT, color TEXT, household_id BLOB, revoked_at INTEGER, pending, PRIMARY KEY (id));
CREATE TABLE friend_card (id BLOB, email TEXT COLLATE NOCASE, PRIMARY KEY (id));
CREATE TABLE account_visible (profile_id BLOB, account_id BLOB, PRIMARY KEY (profile_id, account_id));
CREATE TABLE household_member (household_id BLOB, account_id BLOB, PRIMARY KEY (household_id, account_id));
CREATE TABLE adult_link (a_id BLOB, b_id BLOB, tv INTEGER, created_at INTEGER, PRIMARY KEY (a_id, b_id));
CREATE TABLE friendship (a_id BLOB, b_id BLOB, created_at INTEGER, PRIMARY KEY (a_id, b_id));
CREATE TABLE friend_request (id BLOB, from_id BLOB, email TEXT COLLATE NOCASE, created_at INTEGER, expires_at INTEGER, PRIMARY KEY (id));
CREATE TABLE friend_request_in (id BLOB, from_id BLOB, created_at INTEGER, expires_at INTEGER, to_id BLOB, PRIMARY KEY (id));
CREATE TABLE friend_request_decline (account_id BLOB, request_id BLOB, created_at INTEGER, PRIMARY KEY (account_id, request_id));
CREATE TABLE profile_offer (id BLOB, profile_id BLOB, household_id BLOB, from_id BLOB, email TEXT COLLATE NOCASE, created_at INTEGER, expires_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, to_id BLOB, PRIMARY KEY (id));
CREATE TABLE profile_offer_in (id BLOB, profile_id BLOB, household_id BLOB, from_id BLOB, created_at INTEGER, expires_at INTEGER, to_id BLOB, PRIMARY KEY (id));
CREATE TABLE profile_offer_decline (account_id BLOB, offer_id BLOB, created_at INTEGER, PRIMARY KEY (account_id, offer_id));
CREATE TABLE account_allow (account_id BLOB, item_id BLOB, PRIMARY KEY (account_id, item_id));
CREATE TABLE watch_state (account_id BLOB, item_id BLOB, position_ms INTEGER, watched INTEGER, play_count INTEGER, last_played_at INTEGER, changed_at INTEGER, edition_id BLOB, PRIMARY KEY (account_id, item_id));
CREATE TABLE playlist_progress (account_id BLOB, playlist_id BLOB, entry_id BLOB, item_id BLOB, seq INTEGER, started_at INTEGER, changed_at INTEGER, PRIMARY KEY (account_id, playlist_id));
CREATE TABLE collection_progress (account_id BLOB, collection_id BLOB, item_id BLOB, seq INTEGER, started_at INTEGER, changed_at INTEGER, PRIMARY KEY (account_id, collection_id));
CREATE TABLE favorite (account_id BLOB, item_id BLOB, created_at INTEGER, PRIMARY KEY (account_id, item_id));
CREATE TABLE favorite_playlist (account_id BLOB, playlist_id BLOB, created_at INTEGER, PRIMARY KEY (account_id, playlist_id));
CREATE TABLE favorite_collection (account_id BLOB, collection_id BLOB, created_at INTEGER, PRIMARY KEY (account_id, collection_id));
CREATE TABLE home_row (account_id BLOB, kind TEXT, position INTEGER, enabled INTEGER, PRIMARY KEY (account_id, kind));
CREATE TABLE playlist (id BLOB, account_id BLOB, name TEXT, kind TEXT, last_played_at INTEGER, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, station_owned INTEGER, owner_id BLOB, PRIMARY KEY (id));
CREATE TABLE playlist_entry (id BLOB, playlist_id BLOB, item_id BLOB, collection_id BLOB, rank TEXT, added_at INTEGER, edition_id BLOB, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, PRIMARY KEY (id));
CREATE TABLE smart_list (id BLOB, playlist_id BLOB, created_at INTEGER, PRIMARY KEY (id));
CREATE TABLE playlist_share (playlist_id BLOB, account_id BLOB, access TEXT, created_at INTEGER, PRIMARY KEY (playlist_id, account_id));
CREATE TABLE playlist_household_share (playlist_id BLOB, household_id BLOB, access TEXT, created_at INTEGER, PRIMARY KEY (playlist_id, household_id));
CREATE TABLE station (id BLOB, account_id BLOB, playlist_id BLOB, name TEXT, shuffled INTEGER, visibility TEXT, rating TEXT, loop INTEGER, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, timing TEXT, household_id BLOB, owner_id BLOB, owner_household_id BLOB, PRIMARY KEY (id));
CREATE TABLE station_day (station_id BLOB, weekday INTEGER, PRIMARY KEY (station_id, weekday));
CREATE TABLE station_time (id BLOB, station_id BLOB, from_minute INTEGER, to_minute INTEGER, PRIMARY KEY (id));
CREATE TABLE station_program (id BLOB, station_id BLOB, item_id BLOB, edition_id BLOB, entry_id BLOB, loop INTEGER, position INTEGER, starts_at INTEGER, ends_at INTEGER, PRIMARY KEY (id));
CREATE TABLE station_loop (station_id BLOB, position INTEGER, entry_id BLOB, item_id BLOB, PRIMARY KEY (station_id, position));
CREATE TABLE cover (id BLOB, playlist_id BLOB, station_id BLOB, item_id BLOB, backdrop INTEGER, created_at INTEGER, PRIMARY KEY (id));
CREATE TABLE download (id BLOB, device_id BLOB, account_id BLOB, item_id BLOB, edition_id BLOB, media_file_id BLOB, quality TEXT, created_at INTEGER, modified_at INTEGER, created_by BLOB, modified_by BLOB, PRIMARY KEY (id));
CREATE TABLE holiday (key TEXT, name TEXT, PRIMARY KEY (key));
CREATE TABLE holiday_date (key TEXT, day TEXT, PRIMARY KEY (key, day));
CREATE TABLE holiday_color (key TEXT, position INTEGER, color TEXT, PRIMARY KEY (key, position));
CREATE TABLE replica_meta (schema INTEGER, version INTEGER, household_id BLOB);
CREATE VIEW item_file AS
  SELECT e.item_id, ef.edition_id, ef.media_file_id FROM edition e JOIN edition_file ef ON ef.edition_id = e.id
/* item_file(item_id,edition_id,media_file_id) */;
CREATE VIEW metadata_setting AS
  SELECT COALESCE(s.metadata_source, 'local') = 'local' AS local_first,
    NOT (COALESCE(s.metadata_source, 'local') = 'remote' AND COALESCE(s.metadata_mode, 'only') = 'only') AS use_local,
    NOT (COALESCE(s.metadata_source, 'local') = 'local' AND COALESCE(s.metadata_mode, 'only') = 'only') AS use_remote
  FROM (SELECT 1) LEFT JOIN server_info s ON s.id = 1
/* metadata_setting(local_first,use_local,use_remote) */;
CREATE VIEW item_shown AS
  SELECT i.id AS item_id,
    CASE WHEN z.use_remote AND r.item_id IS NOT NULL THEN r.provider ELSE '' END AS provider,
    CASE WHEN z.use_remote THEN r.provider_id END AS provider_id,
    CASE WHEN z.use_remote AND r.item_id IS NOT NULL THEN r.status ELSE 'unmatched' END AS status,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.title END, CASE WHEN z.use_remote THEN r.title END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.title END, CASE WHEN z.use_local THEN l.title END) END AS title,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.overview END, CASE WHEN z.use_remote THEN r.overview END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.overview END, CASE WHEN z.use_local THEN l.overview END) END AS overview,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.release_date END, CASE WHEN z.use_remote THEN r.release_date END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.release_date END, CASE WHEN z.use_local THEN l.release_date END) END AS release_date,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.runtime_minutes END, CASE WHEN z.use_remote THEN r.runtime_minutes END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.runtime_minutes END, CASE WHEN z.use_local THEN l.runtime_minutes END) END AS runtime_minutes,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.content_rating END, CASE WHEN z.use_remote THEN r.content_rating END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.content_rating END, CASE WHEN z.use_local THEN l.content_rating END) END AS content_rating,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.poster_path END, CASE WHEN z.use_remote THEN r.poster_path END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.poster_path END, CASE WHEN z.use_local THEN l.poster_path END) END AS poster_path,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.backdrop_path END, CASE WHEN z.use_remote THEN r.backdrop_path END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.backdrop_path END, CASE WHEN z.use_local THEN l.backdrop_path END) END AS backdrop_path,
    CASE WHEN z.local_first THEN COALESCE(CASE WHEN z.use_local THEN l.external_id END, CASE WHEN z.use_remote THEN r.external_id END)
      ELSE COALESCE(CASE WHEN z.use_remote THEN r.external_id END, CASE WHEN z.use_local THEN l.external_id END) END AS external_id,
    CASE WHEN z.use_remote THEN r.fetched_at ELSE l.fetched_at END AS fetched_at,
    CASE WHEN z.use_remote THEN r.retry_at END AS retry_at,
    CASE WHEN z.use_remote AND r.poster_path IS NOT NULL AND NOT (z.local_first AND z.use_local AND l.poster_path IS NOT NULL)
      THEN r.provider ELSE 'local' END AS poster_from,
    CASE WHEN z.use_remote AND r.backdrop_path IS NOT NULL AND NOT (z.local_first AND z.use_local AND l.backdrop_path IS NOT NULL)
      THEN r.provider ELSE 'local' END AS backdrop_from
  FROM item i CROSS JOIN metadata_setting z
    LEFT JOIN item_metadata l ON l.item_id = i.id AND l.source = 'local'
    LEFT JOIN item_metadata r ON r.item_id = i.id AND r.source = 'remote'
  WHERE z.use_local AND l.item_id IS NOT NULL OR z.use_remote AND r.item_id IS NOT NULL
/* item_shown(item_id,provider,provider_id,status,title,overview,release_date,runtime_minutes,content_rating,poster_path,backdrop_path,external_id,fetched_at,retry_at,poster_from,backdrop_from) */;
CREATE VIEW item_genre_shown AS
  SELECT g.item_id, g.genre_id FROM item_genre g CROSS JOIN metadata_setting z
  WHERE g.source = CASE
    WHEN z.local_first AND z.use_local AND EXISTS (SELECT 1 FROM item_genre x WHERE x.item_id = g.item_id AND x.source = 'local') THEN 'local'
    WHEN NOT z.local_first AND z.use_remote AND EXISTS (SELECT 1 FROM item_genre x WHERE x.item_id = g.item_id AND x.source = 'remote') THEN 'remote'
    WHEN z.local_first AND z.use_remote THEN 'remote'
    WHEN NOT z.local_first AND z.use_local THEN 'local' END
/* item_genre_shown(item_id,genre_id) */;
CREATE VIEW credit_shown AS
  SELECT c.* FROM credit c CROSS JOIN metadata_setting z WHERE z.use_remote
/* credit_shown(id,item_id,person_id,kind,character,job,department,position) */;
CREATE VIEW item_keyword_shown AS
  SELECT k.* FROM item_keyword k CROSS JOIN metadata_setting z WHERE z.use_remote
/* item_keyword_shown(item_id,keyword_id) */;
CREATE VIEW membership AS
  SELECT id AS account_id, household_id FROM account WHERE household_id IS NOT NULL
  UNION
  SELECT account_id, household_id FROM household_member
/* membership(account_id,household_id) */;
CREATE VIEW playlist_reach AS
  SELECT playlist_id, account_id, access FROM playlist_share
  UNION ALL
  SELECT s.playlist_id, m.account_id, s.access FROM playlist_household_share s JOIN membership m ON m.household_id = s.household_id
/* playlist_reach(playlist_id,account_id,access) */;
CREATE VIEW profile_home_row AS
SELECT a.id AS account_id, k.kind, COALESCE(r.position, 100 + k.rank) AS position, COALESCE(r.enabled, 1) AS enabled
FROM account a
CROSS JOIN (SELECT 'next_up' AS kind, 0 AS rank UNION ALL SELECT 'on_now', 1 UNION ALL SELECT 'occasion', 2
  UNION ALL SELECT 'recently_added', 3 UNION ALL SELECT 'new_videos', 4) k
LEFT JOIN home_row r ON r.account_id = a.id AND r.kind = k.kind
/* profile_home_row(account_id,kind,position,enabled) */;
CREATE VIEW profile_audience AS SELECT id AS account_id, kind = 'kid' AS mode,
		CASE WHEN kind = 'kid' THEN 1 WHEN hide_kids_content THEN 2 ELSE 0 END AS browse_mode,
		kind = 'kid' AND filter_mode = 'allow_list' AS allow_list,
		CASE movie_ceiling WHEN 'G' THEN ',G,' WHEN 'PG' THEN ',G,PG,' WHEN 'PG-13' THEN ',G,PG,PG-13,' WHEN 'R' THEN ',G,PG,PG-13,R,' WHEN 'NC-17' THEN ',G,PG,PG-13,R,NC-17,' ELSE ',,' END AS movie, CASE tv_ceiling WHEN 'TV-Y' THEN ',TV-Y,' WHEN 'TV-Y7' THEN ',TV-Y,TV-Y7,' WHEN 'TV-G' THEN ',TV-Y,TV-Y7,TV-G,' WHEN 'TV-PG' THEN ',TV-Y,TV-Y7,TV-G,TV-PG,' WHEN 'TV-14' THEN ',TV-Y,TV-Y7,TV-G,TV-PG,TV-14,' WHEN 'TV-MA' THEN ',TV-Y,TV-Y7,TV-G,TV-PG,TV-14,TV-MA,' ELSE ',,' END AS tv
	FROM account
/* profile_audience(account_id,mode,browse_mode,allow_list,movie,tv) */;
CREATE VIEW profile_item AS SELECT a.account_id, item.id AS item_id FROM profile_audience a CROSS JOIN item
	WHERE (a.browse_mode = 0 OR a.browse_mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.browse_mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END)
/* profile_item(account_id,item_id) */;
CREATE VIEW profile_item_open AS SELECT a.account_id, item.id AS item_id FROM profile_audience a CROSS JOIN item
	WHERE (a.mode = 0 OR a.mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END)
/* profile_item_open(account_id,item_id) */;
CREATE VIEW profile_art AS SELECT a.account_id, i.id AS item_id, '/api/v2/artwork/' || NULLIF(COALESCE(CASE WHEN i.kind = 'artist' THEN (SELECT COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = al.parent_id))) FROM item al
			WHERE al.parent_id = i.id AND al.kind = 'album' AND NULLIF(COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = al.parent_id))), '') IS NOT NULL
				AND (NOT a.mode OR CASE al.kind WHEN 'song' THEN al.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = al.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = al.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = al.id)))
		ELSE 0 END)
			ORDER BY al.parsed_year IS NULL, al.parsed_year DESC, COALESCE(al.sort_title, al.parsed_title) COLLATE NOCASE, al.id LIMIT 1)
		ELSE COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = i.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = i.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = i.parent_id))) END, ''), '') AS poster_url,
		'/api/v2/artwork/' || NULLIF(CASE WHEN i.kind = 'artist' THEN '' ELSE COALESCE(COALESCE((SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = i.id), (SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = i.parent_id),
		(SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = i.parent_id))), '') END, '') AS backdrop_url
	FROM profile_audience a CROSS JOIN item i
/* profile_art(account_id,item_id,poster_url,backdrop_url) */;
CREATE VIEW profile_collection_art AS SELECT a.account_id, c.id AS collection_id,
		'/api/v2/artwork/' || NULLIF(COALESCE('w500' || NULLIF(c.poster_path, ''), (SELECT COALESCE(CASE WHEN item.kind = 'artist' THEN (SELECT COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = al.parent_id))) FROM item al
			WHERE al.parent_id = item.id AND al.kind = 'album' AND NULLIF(COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = al.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = al.parent_id))), '') IS NOT NULL
				AND (NOT 0 OR CASE al.kind WHEN 'song' THEN al.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = al.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = al.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = al.id)))
		ELSE 0 END)
			ORDER BY al.parsed_year IS NULL, al.parsed_year DESC, COALESCE(al.sort_title, al.parsed_title) COLLATE NOCASE, al.id LIMIT 1)
		ELSE COALESCE((SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = item.id), (SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = item.parent_id),
		(SELECT CASE WHEN COALESCE(m.poster_path, '') = '' THEN NULL WHEN m.poster_from = 'tmdb' THEN 'w500' || m.poster_path
		ELSE CASE WHEN m.poster_path LIKE 'images/caa/%' OR m.poster_path LIKE 'thumbnails/local/%' OR m.poster_path LIKE 'thumbnails/music/%'
			OR m.poster_path LIKE 'cache/youtube/%' THEN substr(m.poster_path, instr(m.poster_path, '/') + 1)
		WHEN m.poster_path LIKE 'caa/%' OR m.poster_path LIKE 'local/%' OR m.poster_path LIKE 'music/%' OR m.poster_path LIKE 'youtube/%' THEN m.poster_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = item.parent_id))) END, '') FROM collection_movie cm JOIN item ON item.id = cm.item_id
		WHERE cm.collection_id = c.id AND (a.browse_mode = 0 OR a.browse_mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.browse_mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END) ORDER BY COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)) IS NULL, COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)), item.sort_title COLLATE NOCASE, item.id LIMIT 1), ''), '') AS poster_url,
		'/api/v2/artwork/' || NULLIF(COALESCE('w1280' || NULLIF(c.backdrop_path, ''), (SELECT CASE WHEN item.kind = 'artist' THEN '' ELSE COALESCE(COALESCE((SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = item.id), (SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = item.parent_id),
		(SELECT CASE WHEN COALESCE(m.backdrop_path, '') = '' THEN NULL WHEN m.backdrop_from = 'tmdb' THEN 'w1280' || m.backdrop_path
		ELSE CASE WHEN m.backdrop_path LIKE 'images/caa/%' OR m.backdrop_path LIKE 'thumbnails/local/%' OR m.backdrop_path LIKE 'thumbnails/music/%'
			OR m.backdrop_path LIKE 'cache/youtube/%' THEN substr(m.backdrop_path, instr(m.backdrop_path, '/') + 1)
		WHEN m.backdrop_path LIKE 'caa/%' OR m.backdrop_path LIKE 'local/%' OR m.backdrop_path LIKE 'music/%' OR m.backdrop_path LIKE 'youtube/%' THEN m.backdrop_path
		ELSE '' END END FROM item_shown m WHERE m.item_id = (SELECT g.parent_id FROM item g WHERE g.id = item.parent_id))), '') END FROM collection_movie cm JOIN item ON item.id = cm.item_id
		WHERE cm.collection_id = c.id AND (a.browse_mode = 0 OR a.browse_mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.browse_mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END) ORDER BY COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)) IS NULL, COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)), item.sort_title COLLATE NOCASE, item.id LIMIT 1), ''), '') AS backdrop_url
	FROM profile_audience a CROSS JOIN collection c
/* profile_collection_art(account_id,collection_id,poster_url,backdrop_url) */;
CREATE VIEW kids_item AS SELECT id AS item_id FROM item WHERE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1)
/* kids_item(item_id) */;
CREATE VIEW occasion_member AS SELECT o.id AS occasion_id, m.id AS item_id FROM occasion o CROSS JOIN item m
	WHERE m.id IN (SELECT om.id FROM item om WHERE om.kind IN ('movie','show')
		AND om.id NOT IN (SELECT ox.item_id FROM occasion_exclusion ox WHERE ox.occasion_id = o.id)
		AND (om.id IN (SELECT oa.item_id FROM occasion_item oa WHERE oa.occasion_id = o.id)
			OR om.id IN (SELECT ik.item_id FROM item_keyword_shown ik JOIN occasion_keyword ok ON ok.keyword_id = ik.keyword_id
				WHERE ok.occasion_id = o.id)))
/* occasion_member(occasion_id,item_id) */;
CREATE VIEW playlist_row AS WITH e AS (SELECT id, rank, item_id, collection_id, edition_id FROM playlist_entry), x AS (
	SELECT e.id AS entry_id, e.rank AS pos, i.id AS item_id, COALESCE(e.edition_id, (SELECT de.id FROM edition de WHERE de.item_id = i.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1)) AS edition_id,
		0 AS k1, 0 AS k2, '' AS k3, 0 AS k4, 0 AS k5, 0 AS k6, 0 AS k7, '' AS k8
	FROM e CROSS JOIN item i ON i.id = e.item_id WHERE i.kind IN ('movie','episode','song','video')
	UNION ALL
	SELECT e.id, e.rank, v.id, (SELECT de.id FROM edition de WHERE de.item_id = v.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), yv.published_at IS NULL, COALESCE(yv.published_at, 0), '', v.added_at, 0, 0, 0, ''
	FROM e CROSS JOIN item v ON v.parent_id = e.item_id AND v.kind = 'video' LEFT JOIN item_metadata yv ON yv.item_id = v.id
	UNION ALL
	SELECT e.id, e.rank, ep.id, (SELECT de.id FROM edition de WHERE de.item_id = ep.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), COALESCE(se.season_number, 0) = 0, se.season_number, '', se.id, 0, 0,
		ep.episode_number, ''
	FROM e CROSS JOIN item se ON se.parent_id = e.item_id AND se.kind = 'season' CROSS JOIN item ep ON ep.parent_id = se.id AND ep.kind = 'episode'
	UNION ALL
	SELECT e.id, e.rank, ep.id, (SELECT de.id FROM edition de WHERE de.item_id = ep.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), 0, 0, '', 0, 0, 0, ep.episode_number, ''
	FROM e CROSS JOIN item ep ON ep.parent_id = e.item_id AND ep.kind = 'episode'
	UNION ALL
	SELECT e.id, e.rank, s.id, (SELECT de.id FROM edition de WHERE de.item_id = s.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), 0, 0, '', 0, COALESCE(s.disc_number, 1), s.track_number IS NULL,
		s.track_number, COALESCE(s.sort_title, s.parsed_title)
	FROM e CROSS JOIN item s ON s.parent_id = e.item_id AND s.kind = 'song'
	UNION ALL
	SELECT e.id, e.rank, s.id, (SELECT de.id FROM edition de WHERE de.item_id = s.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), al.parsed_year IS NULL, -al.parsed_year,
		COALESCE(al.sort_title, al.parsed_title), al.id, COALESCE(s.disc_number, 1), s.track_number IS NULL, s.track_number,
		COALESCE(s.sort_title, s.parsed_title)
	FROM e CROSS JOIN item al ON al.parent_id = e.item_id AND al.kind = 'album' CROSS JOIN item s ON s.parent_id = al.id AND s.kind = 'song'
	UNION ALL
	SELECT e.id, e.rank, s.id, (SELECT de.id FROM edition de WHERE de.item_id = s.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), al.parsed_year IS NULL, -al.parsed_year,
		COALESCE(al.sort_title, al.parsed_title), al.id, COALESCE(s.disc_number, 1), s.track_number IS NULL, s.track_number,
		COALESCE(s.sort_title, s.parsed_title)
	FROM e CROSS JOIN item s ON s.artist_id = e.item_id AND +s.kind = 'song' CROSS JOIN item al ON al.id = s.parent_id AND al.parent_id != e.item_id
	UNION ALL
	SELECT e.id, e.rank, item.id, (SELECT de.id FROM edition de WHERE de.item_id = item.id
		AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id)
		ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id
			WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1), 0, 0,
		COALESCE(COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)), '~'), 0, 0, 0, 0, item.sort_title
	FROM e CROSS JOIN collection_movie cm ON cm.collection_id = e.collection_id CROSS JOIN item ON item.id = cm.item_id
) 
		SELECT pe.playlist_id, ROW_NUMBER() OVER (PARTITION BY pe.playlist_id ORDER BY x.pos, x.entry_id, x.k1, x.k2, x.k3 COLLATE NOCASE, x.k4, x.k5, x.k6, x.k7, x.k8 COLLATE NOCASE, x.item_id) - 1 AS seq, x.entry_id,
			x.item_id, x.edition_id, (SELECT COALESCE(re.runtime_ms, (SELECT f.duration_ms FROM edition_file rf JOIN media_file f ON f.id = rf.media_file_id
	WHERE rf.edition_id = re.id ORDER BY f.size_bytes DESC, f.id LIMIT 1)) FROM edition re WHERE re.id = x.edition_id) AS runtime_ms
		FROM x CROSS JOIN playlist_entry pe ON pe.id = x.entry_id WHERE (x.edition_id IS NULL OR EXISTS (SELECT 1 FROM edition_file vf WHERE vf.edition_id = x.edition_id))
/* playlist_row(playlist_id,seq,entry_id,item_id,edition_id,runtime_ms) */;
CREATE VIEW profile_playlist AS SELECT a.account_id, p.id AS playlist_id FROM profile_audience a CROSS JOIN playlist p
	WHERE NOT p.station_owned AND (p.account_id = a.account_id
		OR p.id IN (SELECT r.playlist_id FROM playlist_reach r WHERE r.account_id = a.account_id) AND (a.mode = 0 OR EXISTS (
			SELECT 1 FROM playlist_row x CROSS JOIN item ON item.id = x.item_id WHERE x.playlist_id = p.id AND (a.mode = 0 OR a.mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END))))
/* profile_playlist(account_id,playlist_id) */;
CREATE VIEW profile_station AS SELECT a.account_id, s.id AS station_id FROM profile_audience a CROSS JOIN station s
	WHERE  (s.account_id = a.account_id OR s.visibility = 'server' OR s.visibility = 'household' AND s.household_id = (SELECT household_id FROM replica_meta)) AND (a.browse_mode = 0 OR
		(SELECT (seen = total OR a.browse_mode = 2 AND seen > 0) FROM (SELECT COUNT(*) AS total, COALESCE(SUM((a.browse_mode = 0 OR a.browse_mode = 2 AND NOT EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id)
		AND COALESCE(vr.audience = 'kids', vr.kind = 'movie' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('G')
			OR vr.kind = 'show' AND (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) IN ('TV-Y','TV-Y7','TV-G')) = 1) OR a.browse_mode = 1 AND CASE (SELECT vl.kind FROM library vl WHERE vl.id = item.library_id)
	WHEN 'music' THEN CASE item.kind WHEN 'song' THEN item.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = item.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = item.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = item.id)))
		ELSE 0 END
	WHEN 'youtube' THEN CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id))
		ELSE EXISTS (SELECT 1 FROM item vc WHERE vc.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND vc.audience IN ('everyone','kids')) END
	ELSE CASE WHEN a.allow_list = 1
		THEN EXISTS (SELECT 1 FROM account_allow vw WHERE vw.account_id = a.account_id AND vw.item_id IN (item.id, item.parent_id,
			(SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id)))
		ELSE EXISTS (SELECT 1 FROM item vr WHERE vr.id = COALESCE((SELECT vp.parent_id FROM item vp WHERE vp.id = item.parent_id), item.parent_id, item.id) AND COALESCE(vr.audience != 'adults',
			instr(CASE vr.kind WHEN 'movie' THEN a.movie ELSE a.tv END, ',' || (SELECT vm.content_rating FROM item_shown vm WHERE vm.item_id = vr.id) || ',') > 0))
	END END)), 0) AS seen
			FROM playlist_row x CROSS JOIN item ON item.id = x.item_id WHERE x.playlist_id = s.playlist_id)))
/* profile_station(account_id,station_id) */;
CREATE VIEW music_artist AS SELECT a.id AS item_id, CASE a.kind WHEN 'song' THEN a.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = a.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = a.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = a.id)))
		ELSE 0 END AS clean,
		(SELECT COUNT(*) FROM item al WHERE al.parent_id = a.id AND al.kind = 'album' AND (0 = 0 OR CASE al.kind WHEN 'song' THEN al.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = al.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = al.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = al.id)))
		ELSE 0 END)) AS album_count, ((SELECT COUNT(*) FROM item al JOIN item s ON s.parent_id = al.id WHERE al.parent_id = a.id AND +s.kind = 'song' AND (0 = 0 OR s.explicit = 0))
		+ (SELECT COUNT(*) FROM item s JOIN item al ON al.id = s.parent_id
			WHERE s.artist_id = a.id AND +s.kind = 'song' AND al.parent_id IS NOT a.id AND (0 = 0 OR s.explicit = 0))) AS song_count,
		(SELECT COUNT(*) FROM item al WHERE al.parent_id = a.id AND al.kind = 'album' AND (1 = 0 OR CASE al.kind WHEN 'song' THEN al.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = al.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = al.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = al.id)))
		ELSE 0 END)) AS clean_album_count, ((SELECT COUNT(*) FROM item al JOIN item s ON s.parent_id = al.id WHERE al.parent_id = a.id AND +s.kind = 'song' AND (1 = 0 OR s.explicit = 0))
		+ (SELECT COUNT(*) FROM item s JOIN item al ON al.id = s.parent_id
			WHERE s.artist_id = a.id AND +s.kind = 'song' AND al.parent_id IS NOT a.id AND (1 = 0 OR s.explicit = 0))) AS clean_song_count
	FROM item a WHERE a.kind = 'artist'
/* music_artist(item_id,clean,album_count,song_count,clean_album_count,clean_song_count) */;
CREATE VIEW music_album AS SELECT al.id AS item_id, ar.parsed_title AS artist_name, CASE al.kind WHEN 'song' THEN al.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = al.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = al.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = al.id)))
		ELSE 0 END AS clean,
		(SELECT COUNT(*) FROM item s WHERE s.parent_id = al.id AND (0 = 0 OR s.explicit = 0)) AS song_count, (SELECT COALESCE(SUM(f.duration_ms), 0) FROM item s JOIN item_file x ON x.item_id = s.id JOIN media_file f ON f.id = x.media_file_id
		WHERE s.parent_id = al.id AND (0 = 0 OR s.explicit = 0)) AS duration_ms,
		(SELECT COUNT(*) FROM item s WHERE s.parent_id = al.id AND (1 = 0 OR s.explicit = 0)) AS clean_song_count, (SELECT COALESCE(SUM(f.duration_ms), 0) FROM item s JOIN item_file x ON x.item_id = s.id JOIN media_file f ON f.id = x.media_file_id
		WHERE s.parent_id = al.id AND (1 = 0 OR s.explicit = 0)) AS clean_duration_ms,
		(EXISTS (SELECT 1 FROM item s WHERE s.parent_id = al.id) AND NOT EXISTS (SELECT 1 FROM item s WHERE s.parent_id = al.id
		AND NOT EXISTS (SELECT 1 FROM item_file x JOIN track t ON t.media_file_id = x.media_file_id
			WHERE x.item_id = s.id AND t.kind = 'audio' AND (t.codec IN ('flac','alac','wavpack') OR substr(t.codec, 1, 4) = 'pcm_')))) AS lossless
	FROM item al JOIN item ar ON ar.id = al.parent_id WHERE al.kind = 'album'
/* music_album(item_id,artist_name,clean,song_count,duration_ms,clean_song_count,clean_duration_ms,lossless) */;
CREATE VIEW music_song AS SELECT s.id AS item_id, al.parsed_title AS album_title, al.parent_id AS album_artist_id, COALESCE(s.artist_id, al.parent_id) AS performer_id,
	COALESCE(pa.parsed_title, ar.parsed_title) AS artist_name,
	(SELECT f.duration_ms FROM item_file x JOIN media_file f ON f.id = x.media_file_id WHERE x.item_id = s.id ORDER BY f.id LIMIT 1) AS duration_ms,
	COALESCE(s.parsed_year, al.parsed_year) AS year,
	(SELECT t.codec FROM item_file x JOIN track t ON t.media_file_id = x.media_file_id WHERE x.item_id = s.id AND t.kind = 'audio'
		ORDER BY x.media_file_id, t.stream_index LIMIT 1) AS codec, (SELECT COUNT(*) > 0 AND COUNT(*) = COUNT(uf.missing_at) FROM item_file ux
		JOIN media_file uf ON uf.id = ux.media_file_id WHERE ux.item_id = s.id) AS unavailable, CASE s.kind WHEN 'song' THEN s.explicit = 0
		WHEN 'album' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.parent_id = s.id AND vs.explicit = 0)
		WHEN 'artist' THEN EXISTS (SELECT 1 FROM item vs WHERE vs.explicit = 0 AND +vs.kind = 'song'
			AND (vs.artist_id = s.id OR vs.parent_id IN (SELECT va.id FROM item va WHERE va.parent_id = s.id)))
		ELSE 0 END AS clean
	FROM item s JOIN item al ON al.id = s.parent_id JOIN item ar ON ar.id = al.parent_id LEFT JOIN item pa ON pa.id = s.artist_id WHERE s.kind = 'song'
/* music_song(item_id,album_title,album_artist_id,performer_id,artist_name,duration_ms,year,codec,unavailable,clean) */;
CREATE INDEX account_household ON account(household_id, id);
CREATE INDEX account_visible_account ON account_visible(account_id);
CREATE INDEX adult_link_b ON adult_link(b_id);
CREATE INDEX collection_movie_item ON collection_movie(item_id);
CREATE INDEX collection_progress_collection ON collection_progress(collection_id);
CREATE INDEX collection_progress_item ON collection_progress(item_id);
CREATE INDEX cover_item ON cover(item_id);
CREATE INDEX credit_person ON credit(person_id);
CREATE INDEX download_device ON download(device_id, account_id, created_at, id);
CREATE INDEX edition_file_file ON edition_file(media_file_id);
CREATE INDEX edition_item ON edition(item_id, id);
CREATE INDEX edition_tag ON edition(item_id, tag COLLATE NOCASE) WHERE tag IS NOT NULL;
CREATE INDEX favorite_collection_collection ON favorite_collection(collection_id);
CREATE INDEX favorite_item ON favorite(item_id);
CREATE INDEX favorite_playlist_playlist ON favorite_playlist(playlist_id);
CREATE INDEX favorite_recent ON favorite(account_id, created_at);
CREATE INDEX friend_request_decline_request ON friend_request_decline(request_id);
CREATE INDEX friend_request_email ON friend_request(email);
CREATE INDEX friend_request_expires ON friend_request(expires_at);
CREATE INDEX friendship_b ON friendship(b_id);
CREATE INDEX household_member_account ON household_member(account_id);
CREATE INDEX item_artist ON item(artist_id) WHERE artist_id IS NOT NULL;
CREATE INDEX item_episode ON item(parent_id, episode_number) WHERE kind = 'episode';
CREATE INDEX item_genre_genre ON item_genre(genre_id);
CREATE INDEX item_keyword_keyword ON item_keyword(keyword_id);
CREATE INDEX item_kind_added ON item(kind, added_at, id);
CREATE INDEX item_kind_sort ON item(kind, sort_title COLLATE NOCASE, id) WHERE sort_title IS NOT NULL;
CREATE INDEX item_kind_title ON item(kind, parsed_title COLLATE NOCASE, id);
CREATE INDEX item_library_kind ON item(library_id, kind, id);
CREATE INDEX item_metadata_external ON item_metadata(provider, external_id) WHERE external_id IS NOT NULL;
CREATE INDEX item_metadata_retry ON item_metadata(retry_at) WHERE retry_at IS NOT NULL;
CREATE INDEX item_parent ON item(parent_id, id);
CREATE INDEX item_season ON item(parent_id, season_number) WHERE kind = 'season';
CREATE INDEX occasion_exclusion_item ON occasion_exclusion(item_id);
CREATE INDEX occasion_item_item ON occasion_item(item_id);
CREATE INDEX person_name ON person(name COLLATE NOCASE);
CREATE INDEX playlist_account ON playlist(account_id, name COLLATE NOCASE, id);
CREATE INDEX playlist_entry_collection ON playlist_entry(collection_id);
CREATE INDEX playlist_entry_edition ON playlist_entry(edition_id) WHERE edition_id IS NOT NULL;
CREATE INDEX playlist_entry_item ON playlist_entry(item_id);
CREATE INDEX playlist_entry_order ON playlist_entry(playlist_id, rank, id);
CREATE INDEX playlist_household_share_household ON playlist_household_share(household_id);
CREATE INDEX playlist_progress_entry ON playlist_progress(entry_id);
CREATE INDEX playlist_progress_item ON playlist_progress(item_id);
CREATE INDEX playlist_progress_playlist ON playlist_progress(playlist_id);
CREATE INDEX playlist_share_account ON playlist_share(account_id);
CREATE INDEX profile_offer_decline_offer ON profile_offer_decline(offer_id);
CREATE INDEX profile_offer_email ON profile_offer(email);
CREATE INDEX profile_offer_expires ON profile_offer(expires_at);
CREATE INDEX profile_offer_from ON profile_offer(from_id);
CREATE INDEX profile_offer_household ON profile_offer(household_id);
CREATE INDEX station_account ON station(account_id);
CREATE INDEX station_playlist ON station(playlist_id);
CREATE INDEX station_program_edition ON station_program(edition_id);
CREATE INDEX station_program_entry ON station_program(entry_id);
CREATE INDEX station_program_item ON station_program(item_id);
CREATE INDEX station_program_time ON station_program(station_id, starts_at);
CREATE INDEX station_time_station ON station_time(station_id);
CREATE INDEX watch_state_edition ON watch_state(edition_id);
CREATE INDEX watch_state_item ON watch_state(item_id);
CREATE INDEX watch_state_recent ON watch_state(account_id, last_played_at);
