#!/bin/bash
# Inside the chroot, before sshd starts (s20/android/autostart.sh sshloop). Safe to run every time.
# - openssh-server (installed once), host keys
# - EON paths for APM (APilotMan): /data/openpilot -> this checkout, /data/params -> openpilot's params,
#   /data/openpilot/selfdrive/apilot.json + apilot.py (APM's settings list)
# - reboot / s20restart for the SSH shell: they ask the Android side (the phone reboots, not the chroot)
set -e
OP=/root/openpilot
if ! command -v sshd > /dev/null; then
  echo "setup_ssh: installing openssh-server"
  DEBIAN_FRONTEND=noninteractive apt-get install -y -q openssh-server > /dev/null || { apt-get update -q > /dev/null; DEBIAN_FRONTEND=noninteractive apt-get install -y -q openssh-server > /dev/null; }
fi
mkdir -p /run/sshd && chmod 755 /run/sshd
[ -f /etc/ssh/ssh_host_ed25519_key ] || ssh-keygen -A > /dev/null
chmod 755 $OP/s20/ssh/authorized_keys.sh
# APM logs in as "comma" (the comma 3 user name): a second name for root, same home and keys
id comma > /dev/null 2>&1 || useradd -o -u 0 -g 0 -M -d /root -s /bin/bash comma

mkdir -p /data /root/.comma/params/d
[ -e /data/openpilot ] || ln -s $OP /data/openpilot
[ -e /data/params ] || ln -s /root/.comma/params /data/params
chmod 755 $OP/selfdrive/apilot.py 2>/dev/null || true

ln -sf $OP/s20/ssh/s20camlist /usr/local/bin/s20camlist  # camera list from SSH (wide camera work)
ln -sf $OP/s20/ssh/s20camdiag /usr/local/bin/s20camdiag  # can two cameras stream at once (read only, restarts openpilot)
ln -sf $OP/s20/ssh/s20camlib /usr/local/bin/s20camlib  # camera service library to Download (for the two-camera patch)
ln -sf $OP/s20/ssh/s20campatch /usr/local/bin/s20campatch  # camera service cost limit 300 until reboot (two cameras at once)
ln -sf $OP/s20/ssh/s20camhal /usr/local/bin/s20camhal  # camera HAL / allocator interfaces (read only)
ln -sf $OP/s20/ssh/s20halprobe /usr/local/bin/s20halprobe  # direct camera HAL bridge test
ln -sf $OP/s20/ssh/s20cammode /usr/local/bin/s20cammode  # camera bridge: hal / dual / uw / main
ln -sf $OP/s20/ssh/s20thermal /usr/local/bin/s20thermal  # thermal services, zones, limits (read only)
ln -sf $OP/s20/ssh/s20buzz /usr/local/bin/s20buzz  # the boot vibration, to try it
ln -sf $OP/s20/ssh/s20bootlogo /usr/local/bin/s20bootlogo  # Samsung boot screen pictures (up_param), read only
ln -sf $OP/s20/ssh/s20bootspin /usr/local/bin/s20bootspin  # early boot screen (GENESIS spinner) in the boot image
ln -sf $OP/s20/ssh/s20boottime /usr/local/bin/s20boottime  # boot stage times, read only
for c in reboot:reboot s20restart:restart; do
  name=${c%%:*}; action=${c##*:}
  cat > /usr/local/sbin/$name <<EOS
#!/bin/sh
# s20: asks the Android side (autostart.sh cmdloop): $action
mkdir -p /s20share/rootcmd && echo $action > /s20share/rootcmd/\$(date +%s%N).cmd && echo "s20: $action requested"
EOS
  chmod 755 /usr/local/sbin/$name
done

# Korean text (commit messages, logs) in SSH: a UTF-8 locale for login shells; without it git/less show <ED><99>...
grep -q "s20 utf-8" /root/.bashrc 2>/dev/null || cat >> /root/.bashrc <<'EOS'
export LANG=C.UTF-8 LC_ALL=C.UTF-8 LESSCHARSET=utf-8  # s20 utf-8
EOS
