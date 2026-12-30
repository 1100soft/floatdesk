//! The error type of the host.

use std::io;
use thiserror::Error;

pub type Result<T> = std::result::Result<T, Error>;

/// What can go wrong in the host. The variants only choose the prefix of the message; no caller
/// decides by them.
#[derive(Debug, Error)]
pub enum Error {
    #[error("X11: {0}")]
    X11(String),
    #[error("encoder: {0}")]
    Encoder(String),
    #[error("{0}")]
    Msg(String),
    #[error(transparent)]
    Io(#[from] io::Error),
}

impl Error {
    pub fn x11(err: impl ToString) -> Self {
        Self::X11(err.to_string())
    }
}
