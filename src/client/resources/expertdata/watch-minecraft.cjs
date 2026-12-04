'use strict';

const minecraft = Number(process.env.EXPERTDATA_MINECRAFT_PID);
if (Number.isSafeInteger(minecraft) && minecraft > 0) {
    const watch = () => {
        try {
            process.kill(minecraft, 0);
        } catch (error) {
            if (error.code === 'ESRCH') process.exit(0);
        }
    };
    watch();
    setInterval(watch, 2000).unref();
}
