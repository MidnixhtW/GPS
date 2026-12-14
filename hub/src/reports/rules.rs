use super::model::{Report, ReportType, Source};

pub const MERGE_RADIUS_M: f64 = 50.0;

pub fn ttl_minutes(kind: ReportType) -> i64 {
    match kind {
        ReportType::Closed | ReportType::Construction => 240,
        _ => 120,
    }
}

pub fn is_expired(r: &Report, now: i64) -> bool {
    match r.source {
        Source::Official(_) => false,
        Source::User => now - r.last_confirmed_minute > ttl_minutes(r.kind),
    }
}

pub fn is_removed(r: &Report) -> bool {
    r.gone_votes >= r.still_votes + 2
}

pub fn is_visible(r: &Report) -> bool {
    matches!(r.source, Source::Official(_)) || r.corroborated
}

pub fn corroborates(existing: &Report, now: i64) -> bool {
    now - existing.created_minute <= 10
}

#[cfg(test)]
mod tests {
    use super::*;
    use uuid::Uuid;

    fn r(kind: ReportType, created: i64, confirmed: i64) -> Report {
        Report {
            id: Uuid::new_v4(),
            kind,
            lat: 0.0,
            lon: 0.0,
            created_minute: created,
            last_confirmed_minute: confirmed,
            still_votes: 0,
            gone_votes: 0,
            corroborated: false,
            source: Source::User,
        }
    }

    #[test]
    fn ttl_by_type() {
        assert_eq!(ttl_minutes(ReportType::Crash), 120);
        assert_eq!(ttl_minutes(ReportType::Closed), 240);
        assert_eq!(ttl_minutes(ReportType::Construction), 240);
    }
    #[test]
    fn expiry_counts_from_last_confirmation() {
        let x = r(ReportType::Police, 0, 100);
        assert!(!is_expired(&x, 220));
        assert!(is_expired(&x, 221));
    }
    #[test]
    fn official_never_expires_by_ttl() {
        let mut x = r(ReportType::Crash, 0, 0);
        x.source = Source::Official("wzdx".into());
        assert!(!is_expired(&x, 10_000));
    }
    #[test]
    fn gone_needs_two_more_than_still() {
        let mut x = r(ReportType::Hazard, 0, 0);
        x.still_votes = 1;
        x.gone_votes = 2;
        assert!(!is_removed(&x));
        x.gone_votes = 3;
        assert!(is_removed(&x));
    }
    #[test]
    fn uncorroborated_user_report_hidden() {
        let x = r(ReportType::Crash, 0, 0);
        assert!(!is_visible(&x));
    }
    #[test]
    fn corroboration_window_is_10_minutes() {
        let x = r(ReportType::Crash, 100, 100);
        assert!(corroborates(&x, 110));
        assert!(!corroborates(&x, 111));
    }
    #[test]
    fn report_type_wire_names() {
        assert_eq!(
            serde_json::to_string(&ReportType::Stalled).unwrap(),
            "\"stalled\""
        );
        assert!(ReportType::from_str("tornado").is_none());
    }
}
