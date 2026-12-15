/*
 * 最近搜尋:點搜尋框時,下面列出這個瀏覽器最近搜過的字。
 * 點一筆會再搜一次,按右邊的叉叉會刪掉那一筆。
 * 只存在使用者自己的瀏覽器(localStorage),伺服器不知道,別人也看不到。
 */
(function (root) {
    "use strict";

    var STORAGE_KEY = "recentSearches";
    var MAX_SAVED = 8;

    /** 把 query 放到最前面;已經有的(不分大小寫)先拿掉,超過 MAX_SAVED 筆時丟掉最舊的。 */
    function add(list, query) {
        var q = (query || "").trim().replace(/\s+/g, " ");
        if (!q) {
            return list.slice();
        }
        var key = q.toLowerCase();
        var rest = list.filter(function (item) { return item.toLowerCase() !== key; });
        return [q].concat(rest).slice(0, MAX_SAVED);
    }

    function remove(list, query) {
        return list.filter(function (item) { return item !== query; });
    }

    /** 搜尋框裡打的字出現在哪幾筆裡面(不分大小寫);沒打字時全部列出。 */
    function matching(list, typed) {
        var t = (typed || "").trim().toLowerCase();
        if (!t) {
            return list.slice();
        }
        return list.filter(function (item) { return item.toLowerCase().indexOf(t) !== -1; });
    }

    var logic = { add: add, remove: remove, matching: matching, MAX_SAVED: MAX_SAVED };
    if (typeof module !== "undefined" && module.exports) {
        module.exports = logic;
        return;
    }

    function load() {
        try {
            var saved = JSON.parse(localStorage.getItem(STORAGE_KEY) || "[]");
            return Array.isArray(saved) ? saved.filter(function (x) { return typeof x === "string"; }) : [];
        } catch (e) {
            return [];
        }
    }

    function save(list) {
        try {
            localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
        } catch (e) {
            // 無痕模式或停用儲存時,不記錄也不影響搜尋
        }
    }

    function setUp() {
        var input = document.getElementById("q");
        var listBox = document.getElementById("recent-list");
        if (!input || !listBox) {
            return;
        }
        var form = input.form;
        var initialValue = input.value;
        var active = -1;

        // 這一頁是一次搜尋的結果(網址有 q),就記下來。不論是從搜尋框、連結還是最近搜尋點進來的都算。
        if (new URLSearchParams(location.search).has("q") && input.value.trim()) {
            save(add(load(), input.value));
        }

        function shown() {
            // 還沒改過搜尋框(例如結果頁上預填的查詢)時列出全部,打了字才篩選
            return matching(load(), input.value === initialValue ? "" : input.value);
        }

        function close() {
            listBox.hidden = true;
            listBox.textContent = "";
            input.setAttribute("aria-expanded", "false");
            input.removeAttribute("aria-activedescendant");
            active = -1;
        }

        function render() {
            var items = shown();
            listBox.textContent = "";
            active = -1;
            input.removeAttribute("aria-activedescendant");
            if (items.length === 0) {
                close();
                return;
            }
            items.forEach(function (query, i) {
                var li = document.createElement("li");
                li.className = "recent-item";
                li.id = "recent-" + i;
                li.setAttribute("role", "option");
                li.setAttribute("aria-selected", "false");
                li.dataset.query = query;

                var icon = document.createElementNS("http://www.w3.org/2000/svg", "svg");
                icon.setAttribute("class", "recent-icon");
                icon.setAttribute("viewBox", "0 0 24 24");
                icon.setAttribute("aria-hidden", "true");
                icon.innerHTML = '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/>';

                var text = document.createElement("span");
                text.className = "recent-text";
                text.textContent = query;

                var removeButton = document.createElement("button");
                removeButton.type = "button";
                removeButton.className = "recent-remove";
                removeButton.tabIndex = -1;
                removeButton.setAttribute("aria-label", listBox.dataset.removeLabel + " " + query);
                removeButton.title = listBox.dataset.removeLabel;
                removeButton.innerHTML = '<svg viewBox="0 0 24 24" width="14" height="14" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2"><path d="M6 6l12 12M18 6L6 18"/></svg>';

                li.appendChild(icon);
                li.appendChild(text);
                li.appendChild(removeButton);
                listBox.appendChild(li);
            });
            listBox.hidden = false;
            input.setAttribute("aria-expanded", "true");
        }

        function highlight(index) {
            var items = listBox.children;
            if (items.length === 0) {
                return;
            }
            if (active >= 0 && items[active]) {
                items[active].setAttribute("aria-selected", "false");
            }
            active = (index + items.length) % items.length;
            items[active].setAttribute("aria-selected", "true");
            input.setAttribute("aria-activedescendant", items[active].id);
        }

        function searchAgain(query) {
            input.value = query;
            close();
            // requestSubmit 會觸發 submit 事件,等待畫面才會出現
            if (form.requestSubmit) {
                form.requestSubmit();
            } else {
                form.submit();
            }
        }

        function forget(query) {
            save(remove(load(), query));
            render();
        }

        input.addEventListener("focus", render);
        input.addEventListener("click", function () {
            if (listBox.hidden) {
                render();
            }
        });
        input.addEventListener("input", render);
        input.addEventListener("blur", close);

        input.addEventListener("keydown", function (e) {
            if (listBox.hidden) {
                if (e.key === "ArrowDown") {
                    render();
                    e.preventDefault();
                }
                return;
            }
            if (e.key === "ArrowDown") {
                highlight(active + 1);
                e.preventDefault();
            } else if (e.key === "ArrowUp") {
                highlight(active - 1);
                e.preventDefault();
            } else if (e.key === "Enter" && active >= 0) {
                searchAgain(listBox.children[active].dataset.query);
                e.preventDefault();
            } else if (e.key === "Delete" && e.shiftKey && active >= 0) {
                forget(listBox.children[active].dataset.query);
                e.preventDefault();
            } else if (e.key === "Escape") {
                close();
                e.preventDefault();
            }
        });

        // mousedown 而不是 click:click 之前搜尋框會先失去焦點,清單就收起來了
        listBox.addEventListener("mousedown", function (e) {
            e.preventDefault();
            var item = e.target.closest(".recent-item");
            if (!item) {
                return;
            }
            if (e.target.closest(".recent-remove")) {
                forget(item.dataset.query);
            } else {
                searchAgain(item.dataset.query);
            }
        });

        // 搜尋框右邊的「清除」按鈕清空後,列出全部
        var clearButton = form.querySelector(".search-clear");
        if (clearButton) {
            clearButton.addEventListener("click", function () {
                initialValue = "";
                render();
            });
        }
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", setUp);
    } else {
        setUp();
    }
})(this);
