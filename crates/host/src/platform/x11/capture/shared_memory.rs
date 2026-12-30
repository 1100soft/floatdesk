//! The memory segment through which the X server hands over captured pixels.

use crate::error::{Error, Result};

/// Mappings are a whole number of these, as the kernel would round them anyway.
const PAGE: usize = 4096;

/// One System V segment mapped into this process. Dropping it removes the mapping.
///
/// The segment is marked for removal as soon as it is mapped, so the kernel frees it with the
/// last attachment, the X server's included, even if this process is killed.
pub(super) struct SharedMemory {
    id: i32,
    addr: *mut libc::c_void,
    len: usize,
}

impl SharedMemory {
    /// Map a new segment of at least `bytes` bytes.
    pub fn create(bytes: usize) -> Result<Self> {
        let len = bytes.max(1).div_ceil(PAGE) * PAGE;
        // SAFETY: these calls take no pointers into Rust memory. The mapping is used only if
        // shmat succeeded.
        unsafe {
            let id = libc::shmget(libc::IPC_PRIVATE, len, libc::IPC_CREAT | 0o600);
            if id < 0 {
                return Err(Error::X11(format!(
                    "shmget failed: {}",
                    std::io::Error::last_os_error()
                )));
            }
            let addr = libc::shmat(id, std::ptr::null(), 0);
            let mapped = if addr as usize == usize::MAX {
                Err(Error::X11(format!(
                    "shmat failed: {}",
                    std::io::Error::last_os_error()
                )))
            } else {
                Ok(Self { id, addr, len })
            };
            libc::shmctl(id, libc::IPC_RMID, std::ptr::null_mut());
            mapped
        }
    }

    /// The segment id under which the X server attaches.
    pub fn id(&self) -> u32 {
        self.id as u32
    }

    /// The first `bytes` bytes, or `None` if the mapping is smaller. Call it only after the server
    /// has replied to the image request, and copy the pixels before sending the next one.
    pub fn bytes(&self, bytes: usize) -> Option<&[u8]> {
        // SAFETY: the mapping is readable for `len` bytes and lives as long as `self`.
        (bytes <= self.len)
            .then(|| unsafe { std::slice::from_raw_parts(self.addr as *const u8, bytes) })
    }
}

impl Drop for SharedMemory {
    fn drop(&mut self) {
        // SAFETY: `addr` came from shmat and is detached exactly once.
        unsafe { libc::shmdt(self.addr) };
    }
}
