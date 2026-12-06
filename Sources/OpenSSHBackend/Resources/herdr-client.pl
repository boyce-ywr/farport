use strict;
use warnings;
use IO::Socket::UNIX;
use File::Temp qw(tempdir);
use POSIX qw(_exit);

my ($herdr, $identity, @ssh) = @ARGV;
my $directory = tempdir('fp-herdr-XXXXXXXX', DIR => '/tmp');
my $path = "$directory/client.sock";
my $listener = IO::Socket::UNIX->new(Type => SOCK_STREAM, Local => $path, Listen => 1)
    or do { rmdir $directory; die "herdr listener: $!" };
my $child = fork();
if (!defined $child) { unlink $path; rmdir $directory; die "herdr bridge: $!" }
if (!$child) {
    my $cleanup = sub { unlink $path; rmdir $directory };
    local $SIG{ALRM} = local $SIG{TERM} = local $SIG{HUP} = sub { $cleanup->(); _exit(1) };
    alarm 15;
    my $stream = $listener->accept();
    alarm 0;
    $cleanup->();
    close $listener;
    defined $stream or die "herdr accept: $!";
    open STDIN, '<&', $stream or die "herdr stdin: $!";
    open STDOUT, '>&', $stream or die "herdr stdout: $!";
    exec '/usr/bin/ssh', @ssh or die "herdr ssh: $!";
}
close $listener;
$ENV{HERDR_CLIENT_SOCKET_PATH} = $path;
$ENV{HERDR_REMOTE_KEYBINDINGS} = 'server';
$ENV{HERDR_REMOTE_PREFERENCES_IDENTITY} = $identity;
$ENV{VSCODE_IPC_HOOK_CLI} //= '';
exec {$herdr} $herdr, 'client' or do { kill 'TERM', $child; die "herdr client: $!" };
