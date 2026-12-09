trace window: 5368 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      34.4     0.42     1.52
input                                                    81      15.1     0.19     0.62
VRI[MainActivity]                                        81      14.9     0.18     0.60
traversal                                                80      13.3     0.17     1.14
draw-VRI[MainActivity]                                   80      12.7     0.16     1.13
AndroidOwner:onTouch                                     98      10.2     0.10     0.32
Record View#draw()                                       80       9.2     0.12     1.08
AndroidOwner:draw                                        79       7.6     0.10     1.01
animation                                                79       5.5     0.07     0.21
postAndWait                                              80       3.0     0.04     0.06
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
AndroidOwner:measureAndLayout                            16       0.9     0.06     0.12
deliverInputEvent src=0x# eventTimeNano=# id=0xe#f        1       0.5     0.52     0.52
ViewPostImeInputStage id=0xe#f                            1       0.5     0.49     0.49
Choreographer#onVsync                                    81       0.4     0.00     0.07
deliverInputEvent src=0x# eventTimeNano=# id=0xf#e        1       0.4     0.40     0.40
ViewPostImeInputStage id=0xf#e                            1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xc7ce#      1       0.4     0.36     0.36
ViewPostImeInputStage id=0xc7ce#                          1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xe#a#       2       0.3     0.16     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xe#c#       1       0.3     0.31     0.31
ViewPostImeInputStage id=0xe#a#                           2       0.3     0.14     0.17
ViewPostImeInputStage id=0xe#c#                           1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xd#db0      1       0.2     0.25     0.25
Compose:onPositionedCallbacks                            16       0.2     0.02     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xebd3f      1       0.2     0.25     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xd5b4b      1       0.2     0.24     0.24
deliverInputEvent src=0x# eventTimeNano=# id=0xf#da       1       0.2     0.24     0.24
deliverInputEvent src=0x# eventTimeNano=# id=0xe0b#       1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc#d06      1       0.2     0.23     0.23
ViewPostImeInputStage id=0xd#db0                          1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xf#ea       1       0.2     0.22     0.22
ViewPostImeInputStage id=0xebd3f7f2                       1       0.2     0.22     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xe6ada      1       0.2     0.22     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xe#afc      1       0.2     0.22     0.22
ViewPostImeInputStage id=0xf#da                           1       0.2     0.22     0.22
ViewPostImeInputStage id=0xe0b#                           1       0.2     0.21     0.21
deliverInputEvent src=0x# eventTimeNano=# id=0xffc#d      1       0.2     0.21     0.21
ViewPostImeInputStage id=0xc#d06                          1       0.2     0.20     0.20
ViewPostImeInputStage id=0xd5b4ba5b                       1       0.2     0.20     0.20

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     484.0     6.05    27.84
Drawing  0.00  0.00 #.00 #.00                            79     478.1     6.05    27.75
eglSwapBuffersWithDamageKHR                              79     427.8     5.41    27.02
egl::Surface::swapWithDamage                             79     427.3     5.41    27.01
WindowSurfaceVk::swapImpl                                79     426.7     5.40    27.01
WindowSurfaceVk::present                                 79     426.6     5.40    27.00
QueuePresentKHR                                          79     423.0     5.35    26.84
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    288      17.1     0.06     0.37
~GraphicBuffer                                           79      16.3     0.21     0.49
flush commands                                           79      16.3     0.21     0.56
freeBuffer                                               79      16.3     0.21     0.49
flush layers                                             65      13.4     0.21     0.33
queueBuffer                                             158       9.6     0.06     0.18
PathStencilCoverOp                                      288       5.9     0.02     0.07
Renderer::flushRenderPassCommands                       288       5.0     0.02     0.13
reportMetricsWithPresentTime                             79       4.9     0.06     4.20
RenderPassCommandBufferHelper::flushToPrimary           288       4.7     0.02     0.13
ContextVk::flushAndSubmitCommands                       288       4.5     0.02     0.16
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      65       4.1     0.06     0.10
SecondaryCommandBuffer::executeCommands                 432       4.0     0.01     0.12
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    288       3.7     0.01     0.04
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          79       3.6     0.05     0.07
FillRectOp                                             1036       3.6     0.00     0.04
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     79       3.1     0.04     0.06
CircularRRectOp                                         994       2.0     0.00     0.01
AtlasTextOp                                             620       1.9     0.00     0.01
DrawAtlasPathOp                                         636       1.7     0.00     0.02
syncFrameState                                           80       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 237       1.3     0.01     0.01
prepareTree                                              80       1.3     0.02     0.04
importBuffer                                             79       1.2     0.02     0.03
CommandQueue::submitCommands                            288       1.2     0.00     0.01
Clear                                                   288       1.1     0.00     0.06
FramebufferVk::clear                                    369       1.1     0.00     0.05
CircleOp                                                504       1.1     0.00     0.25
GetPhysicalDeviceSurfaceCapabilities2KHR                237       1.1     0.00     0.01
Renderer::flushOutsideRPCommands                        144       1.1     0.01     0.05
Acquire Swap Image Before Swap                           79       1.1     0.01     0.11
query                                                  1825       1.0     0.00     0.01
AcquireNextImageKHR                                      79       1.0     0.01     0.11
