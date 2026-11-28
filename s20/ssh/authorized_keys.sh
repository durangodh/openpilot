#!/bin/sh
# Keys allowed to log in (sshd AuthorizedKeysCommand): comma's setup key, as on EON (APM and the comma tools use it),
# and the GitHub keys set in the S20 settings (developer -> SSH keys, param GithubSshKeys)
cat /root/openpilot/s20/ssh/comma_setup.pub 2>/dev/null
cat /root/.comma/params/d/GithubSshKeys 2>/dev/null
echo
