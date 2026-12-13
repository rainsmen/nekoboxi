//go:build linux || android

package libcore

import (
	"context"
	"errors"
	"golang.org/x/sys/unix"
	"time"
)

// Keep ownership of the fd on this goroutine. Closing it from a cancellation
// goroutine can race descriptor reuse or android_res_nresult's own close.
func waitDNSResponse(ctx context.Context, fd int) error {
	evFd, err := unix.Eventfd(0, unix.EFD_NONBLOCK|unix.EFD_CLOEXEC)
	if err != nil {
		return err
	}
	defer unix.Close(evFd)

	stop := context.AfterFunc(ctx, func() {
		var b [8]byte
		b[0] = 1
		_, _ = unix.Write(evFd, b[:])
	})
	defer stop()

	fds := []unix.PollFd{
		{Fd: int32(fd), Events: unix.POLLIN | unix.POLLERR},
		{Fd: int32(evFd), Events: unix.POLLIN},
	}
	for {
		if err := ctx.Err(); err != nil {
			return err
		}
		timeout := -1
		if deadline, ok := ctx.Deadline(); ok {
			remaining := int(time.Until(deadline).Milliseconds())
			if remaining <= 0 {
				return context.DeadlineExceeded
			}
			timeout = remaining
		}
		n, err := unix.Poll(fds, timeout)
		if errors.Is(err, unix.EINTR) {
			continue
		}
		if err != nil {
			return err
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if n > 0 {
			if fds[0].Revents&unix.POLLNVAL != 0 {
				return unix.EBADF
			}
			if fds[0].Revents != 0 {
				return nil
			}
		}
	}
}
