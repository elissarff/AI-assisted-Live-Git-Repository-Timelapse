#!/bin/sh
set -eu
case "${SSH_ORIGINAL_COMMAND:-}" in
    release) exec sudo -n /usr/local/sbin/gitlapse-release ;;
    backup) exec sudo -n /usr/local/sbin/gitlapse-backup-transfer export ;;
    backup-confirm) exec sudo -n /usr/local/sbin/gitlapse-backup-transfer confirm ;;
    *) echo 'Only release, backup, and backup-confirm commands are allowed.' >&2; exit 64 ;;
esac
