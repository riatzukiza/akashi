;;; What is open in Emacs, as JSON in base64.  -*- lexical-binding: t -*-
;; Sent to the Emacs server by emacs.cljs every few seconds, so it only looks: it defines
;; nothing, touches no file or network, and gives up rather than ask you anything.
(let* ((inhibit-interaction t)
       (inhibit-quit nil)
       (yes (lambda (x) (if x t :false)))
       ;; JSON has no room for the raw bytes that a name may have in it
       (text (lambda (s)
               (concat (seq-filter (lambda (c) (or (< c #xd800) (< #xdfff c #x110000)))
                                   (or s "")))))
       (number (lambda (w)
                 (let ((s (prin1-to-string w)))
                   (if (string-match "\\`#<window \\([0-9]+\\)" s)
                       (string-to-number (match-string 1 s))
                     0))))
       ;; frame-id is new in Emacs 31. Before, a frame can go by its own minibuffer
       (frame-number (lambda (f)
                       (cond ((fboundp 'frame-id) (frame-id f))
                             ((eq f (window-frame (minibuffer-window f)))
                              (funcall number (minibuffer-window f)))
                             (t (funcall number (frame-first-window f))))))
       (node nil))
  (setq node
        (lambda (tree selected)
          (if (windowp tree)
              (list :window (funcall number tree)
                    :buffer (funcall text (buffer-name (window-buffer tree)))
                    :selected (funcall yes (eq tree selected))
                    :edges (vconcat (window-edges tree)))
            (list :below (funcall yes (car tree))
                  :edges (vconcat (nth 1 tree))
                  :parts (vconcat (mapcar (lambda (part) (funcall node part selected))
                                          (nthcdr 2 tree)))))))
  (base64-encode-string
   (json-serialize
    (list
     :pid (emacs-pid)
     :started (floor (float-time before-init-time))
     :version emacs-version
     :frames
     (vconcat
      (delq nil
            (mapcar
             (lambda (f)
               ;; a daemon has a frame that is nowhere to be seen
               (unless (equal (terminal-name (frame-terminal f)) "initial_terminal")
                 (let ((tty (frame-parameter f 'tty))
                       (xid (frame-parameter f 'outer-window-id)))
                   (list :id (funcall frame-number f)
                         :xid (if (stringp xid) xid :null)
                         :tty (if (stringp tty) tty :null)
                         :terminal (funcall yes (eq t (framep f)))
                         :visible (funcall yes (eq t (frame-visible-p f)))
                         :focused (funcall yes (eq t (frame-focus-state f)))
                         :tree (funcall node (car (window-tree f)) (frame-selected-window f))))))
             (frame-list))))
     :buffers
     (vconcat
      (delq nil
            (mapcar
             (lambda (b)
               (unless (string-prefix-p " " (buffer-name b))
                 (with-current-buffer b
                   (let* ((file (or buffer-file-truename buffer-file-name))
                          (away (file-remote-p (or file default-directory "")))
                          ;; not always where the file is, and looking there could take long
                          (far (and default-directory (file-remote-p default-directory)))
                          (process (get-buffer-process b))
                          (pid (and process (process-id process))))
                     (list :name (funcall text (buffer-name b))
                           :file (if (and file (not away))
                                     (funcall text (expand-file-name file)) :null)
                           :folder (if (and default-directory (not away) (not far))
                                       (funcall text (directory-file-name
                                                      (expand-file-name default-directory)))
                                     :null)
                           :remote (funcall yes away)
                           :mode (symbol-name major-mode)
                           :modified (funcall yes (and buffer-file-name (buffer-modified-p b)))
                           :readonly (funcall yes buffer-read-only)
                           :size (buffer-size b)
                           :process (funcall yes process)
                           :pid (if (integerp pid) pid :null))))))
             (buffer-list))))))
   t))
