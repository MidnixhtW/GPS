//! In-memory rate limiter. Keys are SHA-256(hourly random salt ‖ IP octets);
//! the raw IP is never stored and nothing is logged. The salt is replaced and
//! all counters cleared whenever the hour changes.

use rand::RngCore;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::Mutex;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Action {
    Report,
    Vote,
    Speed,
}

impl Action {
    fn limit(self) -> u32 {
        match self {
            Action::Report => 10,
            Action::Vote => 60,
            Action::Speed => 2000,
        }
    }
}

struct State {
    hour: i64,
    salt: [u8; 32],
    counters: HashMap<([u8; 32], Action), u32>,
}

pub struct RateLimiter {
    state: Mutex<State>,
}

fn random_salt() -> [u8; 32] {
    let mut salt = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut salt);
    salt
}

impl Default for RateLimiter {
    fn default() -> Self {
        Self::new()
    }
}

impl RateLimiter {
    pub fn new() -> Self {
        RateLimiter {
            state: Mutex::new(State {
                hour: i64::MIN,
                salt: random_salt(),
                counters: HashMap::new(),
            }),
        }
    }

    /// Returns true and counts the action if the key is under its hourly limit.
    /// `now` is minutes since the Unix epoch.
    pub fn allow(&self, ip: IpAddr, action: Action, now: i64) -> bool {
        let hour = now.div_euclid(60);
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if st.hour != hour {
            st.hour = hour;
            st.salt = random_salt();
            st.counters.clear();
        }
        let mut hasher = Sha256::new();
        hasher.update(st.salt);
        match ip {
            IpAddr::V4(v4) => hasher.update(v4.octets()),
            IpAddr::V6(v6) => hasher.update(v6.octets()),
        }
        let key: [u8; 32] = hasher.finalize().into();
        let count = st.counters.entry((key, action)).or_insert(0);
        if *count >= action.limit() {
            return false;
        }
        *count += 1;
        true
    }

    #[cfg(test)]
    fn salt(&self) -> [u8; 32] {
        self.state.lock().unwrap_or_else(|e| e.into_inner()).salt
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn eleventh_report_in_an_hour_is_refused() {
        let rl = RateLimiter::new();
        let ip = "203.0.113.5".parse().unwrap();
        for _ in 0..10 {
            assert!(rl.allow(ip, Action::Report, 60));
        }
        assert!(!rl.allow(ip, Action::Report, 60));
    }

    #[test]
    fn actions_count_separately() {
        let rl = RateLimiter::new();
        let ip = "203.0.113.5".parse().unwrap();
        for _ in 0..10 {
            assert!(rl.allow(ip, Action::Report, 60));
        }
        assert!(!rl.allow(ip, Action::Report, 60));
        assert!(rl.allow(ip, Action::Vote, 60));
        for _ in 0..59 {
            assert!(rl.allow(ip, Action::Vote, 60));
        }
        assert!(!rl.allow(ip, Action::Vote, 60));
        for _ in 0..2000 {
            assert!(rl.allow(ip, Action::Speed, 60));
        }
        assert!(!rl.allow(ip, Action::Speed, 60));
    }

    #[test]
    fn new_hour_resets_and_rotates_salt() {
        let rl = RateLimiter::new();
        let ip = "203.0.113.5".parse().unwrap();
        for _ in 0..10 {
            assert!(rl.allow(ip, Action::Report, 60));
        }
        assert!(!rl.allow(ip, Action::Report, 119));
        let salt_before = rl.salt();
        assert!(rl.allow(ip, Action::Report, 120));
        assert_ne!(salt_before, rl.salt());
    }

    #[test]
    fn ips_are_independent() {
        let rl = RateLimiter::new();
        let a = "203.0.113.5".parse().unwrap();
        let b = "2001:db8::1".parse().unwrap();
        for _ in 0..10 {
            assert!(rl.allow(a, Action::Report, 60));
        }
        assert!(!rl.allow(a, Action::Report, 60));
        assert!(rl.allow(b, Action::Report, 60));
    }
}
