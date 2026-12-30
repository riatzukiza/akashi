;;; Tells Akashi which commands run. -*- lexical-binding: t -*-
;; Loaded by activity.cljs with the socket to tell it to. Ends when that closes, or when
;; nobody listens any more, and leaves nothing behind. Says nothing about what you type:
;; letters are only counted. It must never slow you down or get in your way.
(lambda (socket)
  (when (fboundp 'akashi--stop) (akashi--stop))
  (let ((akashi nil) (before nil) (typed 0) (typed-at nil) (waiting 0) (seen (make-hash-table :test 'eq))
        (unknown nil) (timer nil))
    (defalias 'akashi--stop
      (lambda ()
        (remove-hook 'pre-command-hook 'akashi--before)
        (remove-hook 'post-command-hook 'akashi--after)
        (when timer (cancel-timer timer))
        (when (process-live-p akashi)
          (set-process-sentinel akashi #'ignore)
          (delete-process akashi))
        (mapc #'fmakunbound '(akashi--stop akashi--before akashi--after))))
    (let ((tell
           (lambda (&rest message)
             ;; sending would wait if Akashi is stuck, so stop well before that
             (if (or (not (process-live-p akashi)) (< 400 (setq waiting (1+ waiting))))
                 (when (fboundp 'akashi--stop) (akashi--stop))
               (process-send-string akashi (concat (json-serialize message) "\n")))))
          (now (lambda () (floor (* 1000 (float-time)))))
          ;; JSON has no room for the raw bytes that a name may have in it
          (clean (lambda (s)
                   (concat (seq-filter (lambda (c) (or (< c #xd800) (< #xdfff c #x110000))) (or s ""))))))
      (setq akashi (make-network-process
                    :name "akashi" :family 'local :service socket :coding 'binary :noquery t
                    :filter (lambda (_ _) (setq waiting 0))
                    :sentinel (lambda (_ _) (when (fboundp 'akashi--stop) (akashi--stop)))))
      ;; finding the file of a command takes a while, so that is for when you pause
      (setq timer
            (run-with-idle-timer
             2 t (lambda ()
                   (dotimes (_ 5)
                     (ignore-errors
                       (let ((command (and (process-live-p akashi) (pop unknown))))
                         (when command
                           (let ((file (ignore-errors (symbol-file command 'defun))))
                             (funcall tell :what "origin" :command (funcall clean (symbol-name command))
                                      :file (if file (funcall clean (file-truename file)) :null))))))))))
      (defalias 'akashi--before
        (lambda ()
          (ignore-errors
            (setq before (list (float-time) (current-buffer)
                               (key-description (this-command-keys-vector))
                               (and buffer-file-name (buffer-modified-p)))))))
      (defalias 'akashi--after
        (lambda ()
          (ignore-errors
            (let* ((command (or this-command real-this-command))
                   (text (if (symbolp command) (symbol-name command) "anonymous")))
              (when (and before command)
                (if (string-match-p "self-insert\\|printing-char\\|send-raw\\|send-self\\|self-input" text)
                    (setq typed (1+ typed) typed-at (or typed-at (funcall now)))
                  (when (< 0 typed)
                    (funcall tell :what "command" :command "self-insert-command" :typed typed :at typed-at)
                    (setq typed 0 typed-at nil))
                  (when (and (symbolp command) (not (gethash command seen)))
                    (puthash command t seen)
                    (push command unknown))
                  (let ((from (nth 1 before)))
                    (funcall tell :what "command" :command text
                             :keys (if (equal "" (nth 2 before)) :null
                                     (funcall clean (nth 2 before)))
                             :at (floor (* 1000 (car before)))
                             :ms (floor (* 1000 (- (float-time) (car before))))
                             :buffer (if (buffer-live-p from) (funcall clean (buffer-name from)) :null)
                             :to (if (eq from (window-buffer)) :null (funcall clean (buffer-name (window-buffer))))
                             :mode (if (buffer-live-p from)
                                       (symbol-name (buffer-local-value 'major-mode from)) :null)
                             :saves (or (and (nth 3 before) (buffer-live-p from)
                                             (not (buffer-modified-p from))
                                             (funcall clean (expand-file-name
                                                             (or (buffer-local-value 'buffer-file-truename from) ""))))
                                        :null)
                             :xid (let ((id (frame-parameter nil 'outer-window-id)))
                                    (if (stringp id) id :null)))))
                (setq before nil))))))
      (add-hook 'pre-command-hook 'akashi--before)
      (add-hook 'post-command-hook 'akashi--after)
      nil)))
