#!/usr/bin/env bash
# scripts/test-pvroot.sh on a Linux with 16 KB pages, as new phones have: Debian with its 16 KB kernel in QEMU. On an ARM computer, after nothing else.
set -euo pipefail
cd "$(dirname "$0")/.."; T=$(mktemp -d "$HOME/pages.XXXX"); trap 'rm -rf "$T"' EXIT
sudo apt-get update -qq; sudo apt-get install -y -qq qemu-system-arm qemu-utils qemu-efi-aarch64 cloud-image-utils gawk
bash scripts/build-pvroot.sh
curl -fsSL --retry 4 -o "$T/disk" https://cloud.debian.org/images/cloud/trixie/latest/debian-13-generic-arm64.qcow2
curl -fsSL --retry 4 https://cloud.debian.org/images/cloud/trixie/latest/SHA512SUMS | grep ' debian-13-generic-arm64.qcow2$' | sed "s|debian-13.*|$T/disk|" | sha512sum -c --quiet -
qemu-img resize -q "$T/disk" 16G
ssh-keygen -q -t ed25519 -N '' -f "$T/key"
printf '#cloud-config\nusers:\n - name: t\n   sudo: ALL=(ALL) NOPASSWD:ALL\n   shell: /bin/bash\n   ssh_authorized_keys: ["%s"]\n' "$(cat "$T/key.pub")" >"$T/user"; cloud-localds "$T/seed" "$T/user"
accel=tcg,thread=multi cpu=max; [ -w /dev/kvm ] && accel=kvm cpu=host; echo "machine: $accel"
qemu-system-aarch64 -M virt -accel "$accel" -cpu "$cpu" -smp 4 -m 6G -bios /usr/share/qemu-efi-aarch64/QEMU_EFI.fd -nographic -serial "file:$T/log" -monitor none \
  -drive "file=$T/disk,if=virtio" -drive "file=$T/seed,if=virtio,format=raw" -nic user,model=virtio,hostfwd=tcp:127.0.0.1:2222-:22 & machine=$!
trap 'kill $machine 2>/dev/null; rm -rf "$T"' EXIT
vm() { ssh -q -i "$T/key" -p 2222 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=10 t@127.0.0.1 "$@"; }
up() { for _ in $(seq 90); do vm true 2>/dev/null && return; sleep 10; done; tail -30 "$T/log"; return 1; }
up; vm 'sudo cloud-init status --wait >/dev/null; sudo apt-get update -qq; sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq linux-image-arm64-16k git gcc make patch curl gawk xz-utils python3 unzip pkg-config libtalloc-dev libfuse3-dev fuse3 >/dev/null 2>&1; k=$(ls /boot/vmlinuz-*16k | sed "s|.*vmlinuz-||"); sudo apt-get remove -y -qq $(dpkg-query -W -f "\${Package} " "linux-image-*" | tr " " "\n" | grep -v 16k) >/dev/null 2>&1; sudo update-grub 2>/dev/null; echo "kernel: $k"'
vm 'sudo reboot' || true; sleep 30; up; vm 'uname -r; getconf PAGESIZE; [ "$(getconf PAGESIZE)" = 16384 ]'
tar -cz --exclude=./.git --exclude=./app/src/main/python . | vm 'mkdir r && tar -xz -C r'
vm 'cd r && SLOW=6 bash scripts/test-pvroot.sh '"${1:-}"
