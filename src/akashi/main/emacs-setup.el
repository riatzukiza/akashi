;;; The layers and packages of Spacemacs, as JSON in base64, or nil. -*- lexical-binding: t -*-
(when (boundp 'configuration-layer--used-layers)
  (let ((inhibit-interaction t)
        (loaded (make-hash-table :test 'equal))
        (asked (mapcar (lambda (l) (if (consp l) (car l) l))
                       (bound-and-true-p dotspacemacs-configuration-layers)))
        (packages nil))
    ;; a package counts as loaded once any file in its folder is
    (dolist (entry load-history)
      (when (and (stringp (car entry))
                 (string-match "/\\([^/]+?\\)-[0-9][0-9.]*/[^/]+\\'" (car entry)))
        (puthash (match-string 1 (car entry)) t loaded)))
    (maphash
     (lambda (key p)
       (when (cfgl-package-used-p p)
         (push (list :name (symbol-name key)
                     :layers (vconcat (mapcar #'symbol-name (oref p :owners)))
                     :loaded (if (or (featurep key) (gethash (symbol-name key) loaded)) t :false))
               packages)))
     configuration-layer--indexed-packages)
    (base64-encode-string
     (json-serialize
       (list :home (file-truename user-emacs-directory)
             :packages-in (file-truename package-user-dir)
             :layers (vconcat
                      (delq nil
                            (mapcar (lambda (name)
                                      (let ((l (gethash name configuration-layer--indexed-layers)))
                                        (when l
                                          (list :name (symbol-name name)
                                                :dir (file-truename (oref l :dir))
                                                :asked (if (memq name asked) t :false)))))
                                    configuration-layer--used-layers)))
             :packages (vconcat packages)))
     t)))
