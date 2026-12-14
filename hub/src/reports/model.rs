use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Serialize, Deserialize, Clone, Copy, PartialEq, Eq, Debug)]
#[serde(rename_all = "lowercase")]
pub enum ReportType {
    Crash,
    Police,
    Hazard,
    Closed,
    Construction,
    Stalled,
}

impl ReportType {
    pub const ALL: [ReportType; 6] = [
        ReportType::Crash,
        ReportType::Police,
        ReportType::Hazard,
        ReportType::Closed,
        ReportType::Construction,
        ReportType::Stalled,
    ];

    pub fn as_str(&self) -> &'static str {
        match self {
            ReportType::Crash => "crash",
            ReportType::Police => "police",
            ReportType::Hazard => "hazard",
            ReportType::Closed => "closed",
            ReportType::Construction => "construction",
            ReportType::Stalled => "stalled",
        }
    }

    #[allow(clippy::should_implement_trait)]
    pub fn from_str(s: &str) -> Option<Self> {
        Some(match s {
            "crash" => ReportType::Crash,
            "police" => ReportType::Police,
            "hazard" => ReportType::Hazard,
            "closed" => ReportType::Closed,
            "construction" => ReportType::Construction,
            "stalled" => ReportType::Stalled,
            _ => return None,
        })
    }
}

/// Where a report came from. The official variant carries the feed name,
/// which is internal and not serialized.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Source {
    User,
    Official(String),
}

impl Serialize for Source {
    fn serialize<S: serde::Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        s.serialize_str(match self {
            Source::User => "user",
            Source::Official(_) => "official",
        })
    }
}

#[derive(Serialize, Clone, PartialEq, Debug)]
pub struct Report {
    pub id: Uuid,
    pub kind: ReportType,
    pub lat: f64,
    pub lon: f64,
    pub created_minute: i64,
    pub last_confirmed_minute: i64,
    pub still_votes: u32,
    pub gone_votes: u32,
    pub corroborated: bool,
    pub source: Source,
}
