use crate::reports::model::ReportType;

/// An incident imported from an official feed.
#[derive(Debug, Clone)]
pub struct OfficialIncident {
    pub kind: ReportType,
    pub lat: f64,
    pub lon: f64,
}
