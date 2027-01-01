// 1) 侧栏「音量键」开关（根作用域）
// 2) 上报"当前正在看的会话"给 Host（会话输入区里的不可见组件）
window.__ModuleLoader__.load({
  id: '@local/dsh-voice-target',
  factory(require) {
    const React = require('react');
    const h = React.createElement;
    const HUB = 'http://127.0.0.1:38472';
    const TOKEN = 'language-channel-local-token';

    function VoiceKeyToggle(props) {
      const wide = !!props.wide;
      const [armed, setArmed] = React.useState(false);
      const [busy, setBusy] = React.useState(false);
      React.useEffect(() => {
        let cancelled = false;
        const load = () => {
          fetch(HUB + '/state?token=' + TOKEN)
            .then((r) => r.json())
            .then((j) => { if (!cancelled && j && typeof j.armed === 'boolean') setArmed(j.armed); })
            .catch(() => {});
        };
        load();
        const timer = setInterval(load, 3000);
        return () => { cancelled = true; clearInterval(timer); };
      }, []);
      const toggle = () => {
        if (busy) return;
        setBusy(true);
        fetch(HUB + '/arm?value=' + (armed ? '0' : '1') + '&token=' + TOKEN, { method: 'POST' })
          .then((r) => r.json())
          .then((j) => { if (j && typeof j.armed === 'boolean') setArmed(j.armed); })
          .catch(() => {})
          .finally(() => setBusy(false));
      };
      return h('button', {
        type: 'button',
        onClick: toggle,
        'aria-pressed': armed,
        title: armed ? '音量键语音已启用：双击音量键开始说话，再按一次结束' : '音量键语音未启用：点此启用后，双击音量键说话',
        style: {
          display: 'flex', alignItems: 'center', justifyContent: 'center', gap: '6px',
          width: wide ? '100%' : '36px', padding: wide ? '6px 10px' : '6px',
          background: armed ? 'rgba(76,175,80,0.16)' : 'transparent',
          color: 'inherit', border: '1px solid ' + (armed ? 'rgba(76,175,80,0.65)' : 'currentColor'),
          borderRadius: '8px', cursor: 'pointer', font: 'inherit', fontSize: '13px',
          opacity: busy ? 0.6 : 1, whiteSpace: 'nowrap',
        },
      },
        h('span', { 'aria-hidden': true, style: { fontSize: wide ? '14px' : '16px', lineHeight: 1 } }, armed ? '🎙️' : '🔇'),
        wide ? h('span', null, armed ? '音量键 开' : '音量键 关') : null,
      );
    }

    function SessionReporter(props) {
      const sid = props && props.sessionId;
      React.useEffect(() => {
        if (!sid) return;
        fetch(HUB + '/session?token=' + TOKEN + '&id=' + encodeURIComponent(String(sid)), { method: 'POST' })
          .catch(() => {});
      }, [sid]);
      return null;
    }

    return {
      inject: ['slots'],
      apply(ctx) {
        ctx.slots.inject('sidebar.footer.action', () => ctx.slots.register({
          name: 'sidebar.footer.action', id: 'voice-key', order: 5, label: '音量键',
        }, VoiceKeyToggle));
        ctx.slots.inject('conversation.composer.dock', () => ctx.slots.register({
          name: 'conversation.composer.dock', id: 'voice-session-reporter', order: 99,
        }, SessionReporter));
      },
    };
  },
});
